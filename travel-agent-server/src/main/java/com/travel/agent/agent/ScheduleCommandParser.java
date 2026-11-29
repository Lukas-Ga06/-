package com.travel.agent.agent;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 单条日程命令（{@link IntentResult#UPDATE_SCHEDULE} / {@link IntentResult#DELETE_SCHEDULE}）的文本解析。
 *
 * <p>规则意图与处理器必须用同一套口径：{@link IntentAgent} 只判断「这句话是不是日程命令」，
 * {@link AssistantIntentHandler} 再取出定位文本与新值。两边各写一份正则迟早会漂移，
 * 所以集中在这里。本类只做文本解析，**不碰数据库**：能不能唯一定位到一条日程，
 * 由处理器结合用户自己的日程列表判断（解析层没有用户上下文）。
 */
final class ScheduleCommandParser {

    /**
     * 日程对象词：出现其中之一才算「在说日程表里的一条」。
     *
     * <p>这是有意收窄：没有对象词的「改到/删掉」往往指行程条目（「把酒店换成民宿」），
     * 那些仍归 {@link IntentResult#MODIFY_ITINERARY}。代价是「把晨跑改到7点」这类
     * 完全不带对象词的说法在规则路径里不会被认成日程命令（有模型时由 LLM 路径兜住）。
     */
    private static final List<String> SCHEDULE_OBJECTS = List.of(
            "日程", "排期", "提醒", "会议", "例会", "评审会", "晨会", "周会", "安排", "约");

    /**
     * 备忘命令：「提醒我明天完成签证」是让助手记一条备忘，不是把某条日程标记完成，
     * 所以带这些说法的消息不参与单条改/删判定（沿用既有 ADD_MEMO 语义）。
     */
    private static final List<String> MEMO_COMMANDS = List.of("提醒我", "记一下", "记个", "别忘了", "记得帮我");

    /** 改期短语：短语之后才是新的日期时间；长的写在前面，避免只吃掉「推迟」漏掉「推迟到」 */
    private static final Pattern RESCHEDULE = Pattern.compile(
            "改到|改在|改至|推迟到|推迟至|推迟|延到|提前到|提前至|换成");

    /** 改名短语：长的写在前面，否则「改名为」只会命中「改名」 */
    private static final Pattern RENAME = Pattern.compile(
            "标题改成|标题改为|名字改成|名字改为|改名为|改名成|改名");

    /** 单条删除动词；带「所有/全部」的批量清空已被 CLEAR_SCHEDULE 先收走 */
    private static final List<String> DELETE_VERBS = List.of("删掉", "删除", "删了", "取消", "移除", "去掉");

    /** 完成态：先判「取消完成/未完成」，否则「完成」会把它们也吃掉 */
    private static final Pattern DONE_REVERT = Pattern.compile("取消完成|标记未完成|未完成|还没完成");
    private static final Pattern DONE_MARK = Pattern.compile("标记完成|已完成|完成");

    /** 疑问句不是命令：「日程完成了吗」不能被当成标记完成 */
    private static final Pattern QUESTION = Pattern.compile("吗|？|\\?|哪些|什么时候|是否");

    /** 标题尾部可以剥掉的词：标题「评审会日程」在「删掉评审会」里也要能命中 */
    private static final List<String> TITLE_SUFFIXES = List.of("日程", "提醒");

    /** 标题上限与 {@code schedule_item.title} 列宽一致（200） */
    static final int MAX_TITLE_LENGTH = 200;

    private ScheduleCommandParser() {
    }

    /**
     * 改期指令：{@code locateText} 是用于定位日程的那半句（改动词之前），其余字段是解析到的新值。
     *
     * <p>null = 这一项没说要改（只更新解析到的字段）；全部为 null 表示「只说了要改，没说改成什么」。
     */
    record UpdateCommand(String locateText, LocalDate newDate, LocalTime newTime, String newTitle, Boolean done) {

        boolean empty() {
            return newDate == null && newTime == null && newTitle == null && done == null;
        }
    }

    /** 消息里是否出现日程对象词 */
    static boolean mentionsScheduleObject(String message) {
        if (message == null) {
            return false;
        }
        for (String word : SCHEDULE_OBJECTS) {
            if (message.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /** 消息是否是一条备忘命令（「提醒我…」「记一下…」） */
    static boolean isMemoCommand(String message) {
        if (message == null) {
            return false;
        }
        for (String word : MEMO_COMMANDS) {
            if (message.contains(word)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 单条改期 / 改名 / 完成态：必须指向日程对象，且带改动词或完成标记；
     * 疑问句与备忘命令不算（它们要么在问状态，要么是新增备忘）。
     */
    static boolean looksLikeUpdate(String message) {
        if (message == null || message.isBlank() || isMemoCommand(message)
                || !mentionsScheduleObject(message) || QUESTION.matcher(message).find()) {
            return false;
        }
        return RESCHEDULE.matcher(message).find() || RENAME.matcher(message).find()
                || DONE_REVERT.matcher(message).find() || DONE_MARK.matcher(message).find();
    }

    /**
     * 单条删除：日程对象 + 删除动词。带「所有/全部」的批量清空由 CLEAR_SCHEDULE 先行处理，
     * 这里是「删一条」的入口。
     */
    static boolean looksLikeDelete(String message) {
        if (message == null || message.isBlank() || isMemoCommand(message)
                || !mentionsScheduleObject(message)) {
            return false;
        }
        for (String verb : DELETE_VERBS) {
            if (message.contains(verb)) {
                return true;
            }
        }
        return false;
    }

    /** 解析改期指令；{@code today} 用于「今天/明天/周五」这类相对日期 */
    static UpdateCommand parseUpdate(String message, LocalDate today) {
        String text = message == null ? "" : message;
        int rescheduleAt = firstIndex(RESCHEDULE, text);
        int renameAt = firstIndex(RENAME, text);

        // 定位只用改动词之前的那半句：「把评审会改名为项目复盘」里的新标题不是定位线索，
        // 否则新标题恰好等于另一条日程标题时会变成「匹配到两条」而拒绝执行。
        String locateText = text;
        int splitAt = rescheduleAt < 0 ? renameAt : renameAt < 0 ? rescheduleAt : Math.min(rescheduleAt, renameAt);
        if (splitAt > 0) {
            locateText = text.substring(0, splitAt);
        }

        LocalDate newDate = null;
        LocalTime newTime = null;
        if (rescheduleAt >= 0) {
            String rest = text.substring(rescheduleAt + matchedLength(RESCHEDULE, text, rescheduleAt));
            MessageParser.ScheduleRequest parsed = MessageParser.parseScheduleRequest(rest);
            if (parsed != null) {
                // parseScheduleRequest 对没有日期文本的输入默认今天，这里只认「明确说了日期」的情况
                MessageParser.DepartureDate explicit = MessageParser.extractDepartureDate(rest, today);
                newDate = explicit.explicit() && explicit.date() != null ? explicit.date() : null;
                newTime = parsed.time();
            }
        }

        String newTitle = null;
        if (renameAt >= 0) {
            String rest = text.substring(renameAt + matchedLength(RENAME, text, renameAt));
            newTitle = cleanTitle(textBeforeNextCommand(rest));
        }

        Boolean done = null;
        if (DONE_REVERT.matcher(text).find()) {
            done = Boolean.FALSE;
        } else if (DONE_MARK.matcher(text).find()) {
            done = Boolean.TRUE;
        }
        return new UpdateCommand(locateText, newDate, newTime, newTitle, done);
    }

    /**
     * 标题（去掉尾部「日程/提醒」）出现在文本里即算标题命中；长度不足 2 的标题不参与匹配，
     * 否则「会」这类单字会把任意一句话都变成「匹配到这条日程」。
     */
    static boolean matchesTitle(String rawTitle, String locateText) {
        String title = normalizeTitle(rawTitle);
        return title.length() >= 2 && locateText != null
                && locateText.toLowerCase(Locale.ROOT).contains(title);
    }

    /** 标题规范化：去首尾空白、去尾部「日程/提醒」、小写（大小写不敏感比较） */
    static String normalizeTitle(String title) {
        String text = title == null ? "" : title.trim().toLowerCase(Locale.ROOT);
        for (String suffix : TITLE_SUFFIXES) {
            while (text.endsWith(suffix) && text.length() >= suffix.length() + 2) {
                text = text.substring(0, text.length() - suffix.length()).trim();
            }
        }
        return text;
    }

    /** 标题边缘可剥离字符；用双指针扫描替代正则，避免用户长输入触发回溯 */
    private static final String TITLE_LEADING_PUNCTUATION = "「『\"'《:：,，、";
    private static final String TITLE_TRAILING_PUNCTUATION = "」』\"'》。.！!？?，,；;";

    /** 解析到的新标题清洗：去引号/书名号/冒号与首尾空白，超长按列宽截断 */
    private static String cleanTitle(String raw) {
        if (raw == null) {
            return null;
        }
        String title = raw.trim();
        int start = 0;
        int end = title.length();
        while (start < end
                && TITLE_LEADING_PUNCTUATION.indexOf(title.charAt(start)) >= 0) {
            start++;
        }
        while (end > start
                && TITLE_TRAILING_PUNCTUATION.indexOf(title.charAt(end - 1)) >= 0) {
            end--;
        }
        title = title.substring(start, end).trim();
        if (title.isEmpty()) {
            return null;
        }
        return title.length() > MAX_TITLE_LENGTH ? title.substring(0, MAX_TITLE_LENGTH) : title;
    }

    /** 新标题只取到下一个命令短语或标点为止：「改名为季度复盘并推迟到后天4点」的标题是「季度复盘」 */
    private static String textBeforeNextCommand(String text) {
        int end = text.length();
        for (Pattern pattern : List.of(RESCHEDULE, RENAME)) {
            Matcher matcher = pattern.matcher(text);
            if (matcher.find()) {
                end = Math.min(end, matcher.start());
            }
        }
        for (int i = 0; i < text.length() && i < end; i++) {
            if ("。，,；;！!？?\n".indexOf(text.charAt(i)) >= 0) {
                end = i;
                break;
            }
        }
        return text.substring(0, end);
    }

    /** 指定规则在文本中的首次出现位置；没有返回 -1 */
    private static int firstIndex(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.start() : -1;
    }

    /** 从 {@code from} 起该规则匹配到的长度（调用方已用 firstIndex 确认命中） */
    private static int matchedLength(Pattern pattern, String text, int from) {
        Matcher matcher = pattern.matcher(text);
        if (matcher.find(from) && matcher.start() == from) {
            return matcher.end() - from;
        }
        return 0;
    }
}