package com.travel.agent.agent;

import com.travel.agent.dto.AgentDtos;
import com.travel.agent.rag.RagDocumentUpsertService;
import com.travel.agent.rag.RagService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「把这段存成攻略」（{@link IntentResult#ADD_KNOWLEDGE}）的解析与落库。
 *
 * <p>攻略库页面入口已移除，对话是用户保存攻略的唯一入口。写入与 {@code POST /api/knowledge/add}
 * 走同一条路径（{@link RagDocumentUpsertService}，按用户 + 标题 + 城市幂等），保存后必须
 * {@link RagService#reload()}，否则内存索引里还是旧内容、本轮之后的检索命中不到。
 *
 * <p>本类只做「解析正文 → 写知识库 → 说明结果」；不调用模型、不访问网络。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KnowledgeCommandHandler {

    /**
     * 保存命令：只认「保存类动词 + 知识类名词」连写的命令句。
     *
     * <p>不能拆成「出现保存 + 出现攻略」两个独立判断：「保存的攻略在哪」这类查询会因此被当成写入，
     * 而且正文里的字眼会让 IntentAgent 误判。{@link IntentAgent} 的规则路径复用同一份正则，
     * 两条路径对「什么算保存攻略」必须只有一个口径。
     */
    static final Pattern SAVE_COMMAND = Pattern.compile(
            "(?:保存|存|记到|记入|记录到)(?:到|进|成|入|至)?(?:这段|这篇|这些|这个)?(?:个人)?"
                    + "(?:攻略库|攻略|笔记库|笔记|知识库|知识)(?:里|中|内)?");

    /** 命令后紧跟的疑问词：「保存攻略在哪看」「保存攻略有什么要求」是在问，不是要保存 */
    private static final Pattern QUESTION_AFTER_COMMAND = Pattern.compile(
            "^(?:在|有|是|怎么|如何|什么|哪|多少|能不能|可以)");

    /** 命令与正文之间的显式分隔（有分隔符时后面一律按正文处理，哪怕正文以疑问词开头） */
    private static final String CONTENT_SEPARATOR = " \t\r\n:：,，、。.｜|";

    /**
     * 是不是「保存攻略」命令句。
     *
     * <p>在 {@link #SAVE_COMMAND} 之上补一条**只在命令后没有分隔符时生效**的疑问判定：
     * 「保存攻略在哪看」「保存攻略有什么要求」问的是状态/规则，不能把「在哪」「有什么要求」
     * 当成正文存进去；而「保存攻略：怎么坐地铁」有冒号，正文可以放心以疑问词开头。
     */
    static boolean looksLikeSaveCommand(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        Matcher matcher = SAVE_COMMAND.matcher(message);
        if (!matcher.find()) {
            return false;
        }
        String rest = message.substring(matcher.end());
        if (rest.isBlank() || CONTENT_SEPARATOR.indexOf(rest.charAt(0)) >= 0) {
            return true;
        }
        return !QUESTION_AFTER_COMMAND.matcher(rest).find();
    }

    /** 标题缺省取正文前 N 字（知识库标题最长 200，这里只取一小段便于阅读） */
    static final int DEFAULT_TITLE_LENGTH = 20;
    /** 标题上限与 rag_document.title 列宽一致 */
    static final int MAX_TITLE_LENGTH = 200;
    /** 正文上限与 POST /api/knowledge/add 的入参校验一致 */
    static final int MAX_CONTENT_LENGTH = 20000;
    /** 「标题 正文」里标题的最长长度：再长就不像标题，整段按正文处理 */
    private static final int MAX_INLINE_TITLE_LENGTH = 40;

    /** 标题/正文之间的分隔：全角竖线优先，兼容半角 | */
    private static final List<Character> TITLE_SEPARATORS = List.of('｜', '|');

    private final RagDocumentUpsertService ragDocumentUpsertService;
    private final RagService ragService;

    /** 保存攻略：解析不出正文时追问示例，正文超长时要求分段，均不写库 */
    public AgentDtos.AgentResult saveKnowledge(AgentContext ctx, IntentResult intent) {
        SavedKnowledge parsed = parse(ctx.getMessage());
        if (parsed.content() == null || parsed.content().isBlank()) {
            return complete(ctx, AgentDtos.AgentResult.builder()
                    .intent(intent.getIntent())
                    .status(AgentDtos.STATUS_COMPLETED)
                    .message("请把要保存的攻略内容一起发给我，比如「保存攻略：西湖晨跑路线｜清晨六点从断桥出发，"
                            + "沿白堤跑五公里」，或者「把这段存成攻略：……」。")
                    .warnings(new ArrayList<>())
                    .build());
        }
        if (parsed.content().length() > MAX_CONTENT_LENGTH) {
            return complete(ctx, AgentDtos.AgentResult.builder()
                    .intent(intent.getIntent())
                    .status(AgentDtos.STATUS_COMPLETED)
                    .message("这段攻略太长了（超过 " + MAX_CONTENT_LENGTH + " 字），请分几段保存。")
                    .warnings(new ArrayList<>())
                    .build());
        }
        String title = parsed.title() == null || parsed.title().isBlank()
                ? defaultTitle(parsed.content()) : parsed.title();
        RagDocumentUpsertService.Outcome outcome = ragDocumentUpsertService.upsert(
                ctx.getUserId(), title, "个人", "personal", parsed.content(), "用户知识库");
        ragService.reload();
        log.info("对话内保存攻略: user={} title={} action={} chunks={}",
                ctx.getUsername(), title, outcome.action(), outcome.chunks());
        return complete(ctx, AgentDtos.AgentResult.builder()
                .intent(intent.getIntent())
                .status(AgentDtos.STATUS_COMPLETED)
                .message(reply(outcome.action(), title, parsed.content()))
                .warnings(new ArrayList<>())
                .build());
    }

    /** 解析结果：{@code title} 为空表示用正文前 20 字，{@code content} 为空表示用户没给正文 */
    record SavedKnowledge(String title, String content) {
    }

    /**
     * 从消息里取出标题与正文，支持三种写法：
     * <ul>
     *   <li>「保存攻略：标题｜正文」（全角/半角竖线分隔）；</li>
     *   <li>「记到攻略库：标题 正文」/「标题换行正文」（首个片段像标题时才拆）；</li>
     *   <li>「把这段存成攻略：正文」（没标题，整段是正文，标题取正文前 20 字）。</li>
     * </ul>
     */
    static SavedKnowledge parse(String message) {
        String text = message == null ? "" : message.trim();
        Matcher matcher = SAVE_COMMAND.matcher(text);
        String remainder = (matcher.find() ? text.substring(matcher.end()) : text)
                .replaceFirst("^[\\s:：,，、。.\\-—]+", "").trim();
        if (remainder.isEmpty()) {
            return new SavedKnowledge(null, null);
        }
        int separator = firstSeparator(remainder);
        if (separator >= 0) {
            String title = cleanTitle(remainder.substring(0, separator));
            String content = remainder.substring(separator + 1).trim();
            return new SavedKnowledge(title, content.isEmpty() ? null : content);
        }
        int titleBreak = firstTitleBreak(remainder);
        if (titleBreak > 0) {
            String title = cleanTitle(remainder.substring(0, titleBreak));
            String content = remainder.substring(titleBreak + 1).trim();
            if (title != null && content.length() > 0) {
                return new SavedKnowledge(title, content);
            }
        }
        return new SavedKnowledge(null, remainder);
    }

    /** 标题缺省值：正文前 20 个字（按码点取，避免把 emoji 的代理对切一半） */
    static String defaultTitle(String content) {
        String text = content.trim();
        int codePoints = Math.min(DEFAULT_TITLE_LENGTH, text.codePointCount(0, text.length()));
        String title = text.substring(0, text.offsetByCodePoints(0, codePoints)).trim();
        return title.length() > MAX_TITLE_LENGTH ? title.substring(0, MAX_TITLE_LENGTH) : title;
    }

    /** 结果文案：说清写到了哪里、多长、后续会不会被检索到；未变化时不假装又写了一次 */
    private static String reply(RagDocumentUpsertService.Action action, String title, String content) {
        String size = "（" + content.length() + " 字）";
        return switch (action) {
            case CREATED -> "📚 已保存到你的个人知识库：《" + title + "》" + size
                    + "。之后做规划和知识问答时我会检索到它。";
            case UPDATED -> "📚 已更新个人知识库里的《" + title + "》" + size
                    + "。之后做规划和知识问答时我会检索到它。";
            case SKIPPED -> "📚 《" + title + "》的内容和知识库里已有的一致" + size + "，没有重复写入。";
        };
    }

    /** 第一个标题分隔符位置（全角｜或半角 |）；没有返回 -1 */
    private static int firstSeparator(String text) {
        int index = -1;
        for (char separator : TITLE_SEPARATORS) {
            int at = text.indexOf(separator);
            if (at >= 0 && (index < 0 || at < index)) {
                index = at;
            }
        }
        return index;
    }

    /**
     * 「标题 正文」的切分点：换行或空白。
     *
     * <p>只在首个片段像标题时才拆（含中文、2–40 字）：「Day 1 visit the museum」这类正文
     * 不会被拆成标题 "Day"，否则用户保存的正文会被切掉前半截。
     */
    private static int firstTitleBreak(String text) {
        for (int i = 0; i < text.length(); i++) {
            char current = text.charAt(i);
            if (current == '\n' || current == '\r' || current == ' ' || current == '\t'
                    || current == '\u3000') {
                String token = cleanTitle(text.substring(0, i));
                boolean lineBreak = current == '\n' || current == '\r';
                boolean plausibleTitle = token != null && token.length() >= 2
                        && token.length() <= MAX_INLINE_TITLE_LENGTH
                        && (lineBreak || token.chars().anyMatch(
                                c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN));
                return plausibleTitle ? i : -1;
            }
        }
        return -1;
    }

    /** 标题边缘可剥离字符；用双指针扫描替代正则，避免用户长输入触发回溯 */
    private static final String TITLE_LEADING_PUNCTUATION = "「『\"'《:：,，、";
    private static final String TITLE_TRAILING_PUNCTUATION = "」』\"'》。.！!？?，,；;";

    /** 标题清洗：去引号/书名号/冒号与首尾空白，按列宽截断；空串返回 null */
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

    private AgentDtos.AgentResult complete(AgentContext ctx, AgentDtos.AgentResult result) {
        // 与其它 handler 同一口径：SSE 的 complete 事件在 handler 里发，
        // 多意图提示必须在这里挂上（引擎 finish 处再挂靠前缀幂等）
        MultiIntentNotices.attach(ctx.getAlsoRequested(), result);
        ctx.emit("complete", result);
        return result;
    }
}