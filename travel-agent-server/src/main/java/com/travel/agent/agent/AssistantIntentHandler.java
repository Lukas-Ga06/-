package com.travel.agent.agent;

import com.travel.agent.dto.AgentDtos;
import com.travel.agent.entity.Memo;
import com.travel.agent.entity.ScheduleItem;
import com.travel.agent.service.FreeTimeService;
import com.travel.agent.service.MemoService;
import com.travel.agent.service.ScheduleService;
import com.travel.agent.util.Recurrence;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 旅行场景内的备忘 / 日程 / 空闲时段答复生成。
 *
 * <p>从 {@link AgentEngine} 抽出，只负责「意图 → 直接执行 + 用户可读文案」；
 * 状态机、路由、取消与 SSE 事件仍由引擎控制。
 *
 * <p>P0 产品收缩后只保留与旅行相关的命令（行程备忘、出行日程提醒、空闲时段查询）：
 * 日报与健康意图已退役，不再有落库入口。日程支持对话内单条改期/改名/标记完成与删除，
 * 定位规则与解析都在 {@link ScheduleCommandParser}，0 条或多条一律列候选追问。
 *
 * <p>备忘/日程会立即落库（记账在 {@link TravelQueryHandler}），因此票据只读会话在
 * 引擎路由前就被拦掉；空闲查询只读，不受该限制。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AssistantIntentHandler {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter MONTH_DAY = DateTimeFormatter.ofPattern("M月d日");

    /** 回答里最多列出的占用条目 / 无时间日程条数 */
    private static final int MAX_LISTED_ITEMS = 5;

    private final MemoService memoService;
    private final ScheduleService scheduleService;
    private final FreeTimeService freeTimeService;

    /** 备忘：添加（旅行待办，如「明天办签证」） */
    public AgentDtos.AgentResult addMemo(AgentContext ctx, IntentResult intent) {
        String content = MessageParser.parseMemoContent(ctx.getMessage());
        if (content == null || content.isBlank()) {
            return complete(ctx, AgentDtos.AgentResult.builder()
                    .intent(intent.getIntent())
                    .status(AgentDtos.STATUS_COMPLETED)
                    .message("请告诉我备忘内容，比如「记一下明天办签证」。")
                    .build());
        }
        Memo memo = memoService.add(ctx.getUserId(), content, ctx.getTripId());
        long open = memoService.openCount(ctx.getUserId());
        return complete(ctx, AgentDtos.AgentResult.builder()
                .intent(intent.getIntent())
                .status(AgentDtos.STATUS_COMPLETED)
                .message("📝 已添加备忘：「" + memo.getContent() + "」。当前待办 " + open + " 项。")
                .warnings(new ArrayList<>())
                .build());
    }

    /** 备忘：查看待办列表 */
    public AgentDtos.AgentResult queryMemo(AgentContext ctx, IntentResult intent) {
        List<Memo> memos = memoService.list(ctx.getUserId());
        List<Memo> open = memos.stream().filter(m -> !m.isDone()).toList();
        long doneCount = memos.size() - open.size();
        if (open.isEmpty()) {
            return complete(ctx, AgentDtos.AgentResult.builder()
                    .intent(intent.getIntent())
                    .status(AgentDtos.STATUS_COMPLETED)
                    .message(doneCount > 0
                            ? "📝 待办都完成啦（另有 " + doneCount + " 项已完成）。说「记一下……」可以添加新备忘。"
                            : "📝 备忘录是空的，说「记一下明天办签证」即可添加。")
                    .warnings(new ArrayList<>())
                    .build());
        }
        StringBuilder sb = new StringBuilder("📝 你的待办共 ").append(open.size()).append(" 项：");
        for (int i = 0; i < open.size(); i++) {
            sb.append("\n").append(i + 1).append(". ").append(open.get(i).getContent());
        }
        if (doneCount > 0) {
            sb.append("\n（另有 ").append(doneCount).append(" 项已完成）");
        }
        return complete(ctx, AgentDtos.AgentResult.builder()
                .intent(intent.getIntent())
                .status(AgentDtos.STATUS_COMPLETED)
                .message(sb.toString())
                .warnings(new ArrayList<>())
                .build());
    }

    /** 日程：添加（出行相关提醒，如「明天下午3点提醒我办签证」） */
    public AgentDtos.AgentResult addSchedule(AgentContext ctx, IntentResult intent) {
        MessageParser.ScheduleRequest request = MessageParser.parseScheduleRequest(ctx.getMessage());
        if (request == null) {
            return complete(ctx, AgentDtos.AgentResult.builder()
                    .intent(intent.getIntent())
                    .status(AgentDtos.STATUS_COMPLETED)
                    .message("请告诉我日程事项，比如「明天下午3点去办签证」。")
                    .build());
        }
        ScheduleItem item = scheduleService.add(ctx.getUserId(), request.title(),
                request.date(), request.time(), null, request.recurrence(), null, ctx.getTripId(), null);
        String timeText = item.getTime() == null ? "" : item.getTime().toString().substring(0, 5) + " ";
        String repeatText = Recurrence.isRecurring(request.recurrence())
                ? "（" + Recurrence.label(request.recurrence()) + "）" : "";
        return complete(ctx, AgentDtos.AgentResult.builder()
                .intent(intent.getIntent())
                .status(AgentDtos.STATUS_COMPLETED)
                .message("📅 已加入日程：" + item.getDate() + " " + timeText + "「" + item.getTitle() + "」"
                        + repeatText + "。")
                .warnings(new ArrayList<>())
                .build());
    }

    /** 日程：查看 */
    public AgentDtos.AgentResult querySchedule(AgentContext ctx, IntentResult intent) {
        List<ScheduleItem> upcoming = scheduleService.upcoming(ctx.getUserId());
        if (upcoming.isEmpty()) {
            return complete(ctx, AgentDtos.AgentResult.builder()
                    .intent(intent.getIntent())
                    .status(AgentDtos.STATUS_COMPLETED)
                    .message("📅 日程是空的，说「明天下午3点去办签证」即可添加。")
                    .warnings(new ArrayList<>())
                    .build());
        }
        StringBuilder sb = new StringBuilder("📅 即将到来的日程：");
        for (ScheduleItem item : upcoming) {
            sb.append("\n· ").append(item.getDate()).append(" ")
                    .append(item.getTime() == null ? "" : item.getTime().toString().substring(0, 5) + " ")
                    .append(item.getTitle());
        }
        return complete(ctx, AgentDtos.AgentResult.builder()
                .intent(intent.getIntent())
                .status(AgentDtos.STATUS_COMPLETED)
                .message(sb.toString())
                .warnings(new ArrayList<>())
                .build());
    }

    /**
     * 日程：单条改期 / 改名 / 标记完成（UPDATE_SCHEDULE）。
     *
     * <p>先唯一定位到用户自己的一条日程，再只更新解析到的字段；定位不到或对上多条时
     * 列出候选并追问，绝不猜——改错一条的代价远大于多问一句。成功后回显旧值 → 新值。
     */
    public AgentDtos.AgentResult updateSchedule(AgentContext ctx, IntentResult intent) {
        String message = ctx.getMessage() == null ? "" : ctx.getMessage();
        ScheduleCommandParser.UpdateCommand command = ScheduleCommandParser.parseUpdate(message, LocalDate.now());
        if (command.empty()) {
            return complete(ctx, AgentDtos.AgentResult.builder()
                    .intent(intent.getIntent())
                    .status(AgentDtos.STATUS_COMPLETED)
                    .message("要改成什么？可以说「把评审会改到明天下午4点」「把评审会改名为项目周会」"
                            + "或「把评审会标记完成」。")
                    .warnings(new ArrayList<>())
                    .build());
        }
        List<ScheduleItem> matches = locate(ctx.getUserId(), command.locateText());
        if (matches.size() != 1) {
            return askWhichSchedule(ctx, intent, matches);
        }
        ScheduleItem item = matches.get(0);
        String before = describe(item);
        boolean unchanged = (command.newTitle() == null || command.newTitle().equals(item.getTitle()))
                && (command.newDate() == null || command.newDate().equals(item.getDate()))
                && (command.newTime() == null || command.newTime().equals(item.getTime()))
                && (command.done() == null || command.done() == item.isDone());
        if (unchanged) {
            return complete(ctx, AgentDtos.AgentResult.builder()
                    .intent(intent.getIntent())
                    .status(AgentDtos.STATUS_COMPLETED)
                    .message("📅「" + item.getTitle() + "」已经是这个样子了，没有需要改的内容。")
                    .warnings(new ArrayList<>())
                    .build());
        }
        ScheduleItem updated = scheduleService.update(ctx.getUserId(), item.getId(),
                command.newTitle(), command.newDate(), command.newTime(), command.done());
        String safeUser = ctx.getUsername() == null ? "null"
                : ctx.getUsername().replace("\r", "_").replace("\n", "_");
        String safeBefore = before.replace("\r", "_").replace("\n", "_");
        String safeAfter = describe(updated).replace("\r", "_").replace("\n", "_");
        log.info("对话内更新日程: user={} scheduleId={} {} -> {}",
                safeUser, item.getId(), safeBefore, safeAfter);
        return complete(ctx, AgentDtos.AgentResult.builder()
                .intent(intent.getIntent())
                .status(AgentDtos.STATUS_COMPLETED)
                .message("📅 已更新日程：" + before + " → " + describe(updated) + "。")
                .warnings(new ArrayList<>())
                .build());
    }

    /**
     * 日程：删除单条（DELETE_SCHEDULE）。
     *
     * <p>批量清空仍走 CLEAR_SCHEDULE 的确认门（可撤销）；这里是用户明确指到某一条的删除，
     * 定位规则与改期共用——0 条或多条一律追问。
     */
    public AgentDtos.AgentResult deleteSchedule(AgentContext ctx, IntentResult intent) {
        List<ScheduleItem> matches = locate(ctx.getUserId(), ctx.getMessage());
        if (matches.size() != 1) {
            return askWhichSchedule(ctx, intent, matches);
        }
        ScheduleItem item = matches.get(0);
        String text = describe(item);
        scheduleService.delete(ctx.getUserId(), item.getId());
        log.info("对话内删除日程: user={} scheduleId={} {}", ctx.getUsername(), item.getId(), text);
        return complete(ctx, AgentDtos.AgentResult.builder()
                .intent(intent.getIntent())
                .status(AgentDtos.STATUS_COMPLETED)
                .message("🗑 已删除日程：" + text + "。需要的话再说一次时间与事项就能重新加回来。")
                .warnings(new ArrayList<>())
                .build());
    }

    /**
     * 定位用户自己的一条日程：标题（去掉「日程/提醒」后缀、长度≥2）出现在文本里即命中。
     * 命中多条时用它所在那半句里明确说出的日期缩小范围（「把明天的评审会改到4点」）；
     * 缩小后仍不是唯一就原样返回，由调用方追问。只查 {@code userId} 名下的日程，天然隔离他人数据。
     */
    private List<ScheduleItem> locate(Long userId, String locateText) {
        List<ScheduleItem> byTitle = scheduleService.list(userId).stream()
                .filter(item -> ScheduleCommandParser.matchesTitle(item.getTitle(), locateText))
                .toList();
        if (byTitle.size() <= 1) {
            return byTitle;
        }
        // 只用「明确说出的日期」做过滤：parseScheduleRequest 对没提日期的输入默认今天，
        // 把默认值当过滤条件会把「明天的那条」误筛成「今天的那条」。
        MessageParser.DepartureDate explicit = MessageParser.extractDepartureDate(locateText, LocalDate.now());
        if (!explicit.explicit() || explicit.date() == null) {
            return byTitle;
        }
        List<ScheduleItem> sameDay = byTitle.stream()
                .filter(item -> explicit.date().equals(item.getDate()))
                .toList();
        return sameDay.isEmpty() ? byTitle : sameDay;
    }

    /** 0 条或多条匹配：列出候选（最多 5 条）并追问，绝不猜 */
    private AgentDtos.AgentResult askWhichSchedule(AgentContext ctx, IntentResult intent,
                                                   List<ScheduleItem> matches) {
        List<ScheduleItem> listed = matches.isEmpty() ? recent(ctx.getUserId()) : matches;
        StringBuilder sb = new StringBuilder("📅 ");
        if (matches.isEmpty()) {
            sb.append("没找到匹配的日程。");
        } else {
            sb.append("匹配到 ").append(matches.size()).append(" 条日程，无法确定是哪一条。");
        }
        if (listed.isEmpty()) {
            sb.append("\n你的日程表还是空的，说「明天下午3点去办签证」可以先建一条。");
            return complete(ctx, AgentDtos.AgentResult.builder()
                    .intent(intent.getIntent())
                    .status(AgentDtos.STATUS_COMPLETED)
                    .message(sb.toString())
                    .warnings(new ArrayList<>())
                    .build());
        }
        int shown = Math.min(listed.size(), MAX_LISTED_ITEMS);
        sb.append("\n候选：");
        for (int i = 0; i < shown; i++) {
            sb.append("\n").append(i + 1).append(". ").append(describe(listed.get(i)));
        }
        if (listed.size() > shown) {
            sb.append("\n（另有 ").append(listed.size() - shown).append(" 条未列出）");
        }
        sb.append("\n请说清是哪一条（带上日期或完整标题），我再执行。");
        return complete(ctx, AgentDtos.AgentResult.builder()
                .intent(intent.getIntent())
                .status(AgentDtos.STATUS_COMPLETED)
                .message(sb.toString())
                .warnings(new ArrayList<>())
                .build());
    }

    /** 「最近的日程」：离今天最近的至多 5 条，按日期时间正序展示，便于用户直接挑一条 */
    private List<ScheduleItem> recent(Long userId) {
        LocalDate today = LocalDate.now();
        List<ScheduleItem> nearest = scheduleService.list(userId).stream()
                .sorted(Comparator.comparingLong((ScheduleItem item)
                        -> Math.abs(ChronoUnit.DAYS.between(today, item.getDate()))))
                .limit(MAX_LISTED_ITEMS)
                .toList();
        return nearest.stream()
                .sorted(Comparator.comparing((ScheduleItem item) -> item.getDate())
                        .thenComparing(item -> item.getTime() == null ? LocalTime.MIN : item.getTime()))
                .toList();
    }

    /** 日程的一句话描述：日期 时间「标题」（已完成）；没有具体时间时不写空位 */
    private String describe(ScheduleItem item) {
        StringBuilder sb = new StringBuilder(monthDay(item.getDate()));
        if (item.getTime() != null) {
            sb.append(' ').append(hm(item.getTime()));
        }
        sb.append("「").append(item.getTitle()).append("」");
        if (item.isDone()) {
            sb.append("（已完成）");
        }
        return sb.toString();
    }

    /** 空闲时段：只读查询，给出空闲段、建议槽位，并在末尾固定下一步引导 */
    public AgentDtos.AgentResult queryFreeTime(AgentContext ctx, IntentResult intent) {
        LocalDate today = LocalDate.now();
        MessageParser.DateRange range = MessageParser.parseFreeTimeRange(ctx.getMessage(), today);
        int minutes = MessageParser.parseMeetingMinutes(ctx.getMessage());
        FreeTimeService.FreeTimeReport report = freeTimeService.query(
                ctx.getUserId(), range.from(), range.to(), minutes);
        return complete(ctx, AgentDtos.AgentResult.builder()
                .intent(intent.getIntent())
                .status(AgentDtos.STATUS_COMPLETED)
                .message(renderFreeTime(report, today))
                // 前端目前只处理 itinerary / budget，未知类型会被忽略；这里保持安全的最小信息
                .focus(AgentDtos.AgentFocus.builder().type("schedule").build())
                .warnings(new ArrayList<>())
                .build());
    }

    private String renderFreeTime(FreeTimeService.FreeTimeReport report, LocalDate today) {
        List<FreeTimeService.DayFreeTime> days = report.days();
        String duration = durationText(report.meetingMinutes());
        String window = hm(report.windowStart()) + "–" + hm(report.windowEnd());
        StringBuilder sb = new StringBuilder("🗓 ");
        if (days.size() == 1) {
            FreeTimeService.DayFreeTime day = days.get(0);
            if (day.suggestions().isEmpty()) {
                sb.append(relativeDay(day.date(), today)).append(' ').append(window)
                        .append(" 没有 ").append(duration).append("以上的连续空闲。");
            } else {
                sb.append(relativeDay(day.date(), today)).append('（').append(monthDay(day.date())).append('）')
                        .append(window).append(" 的空闲：").append(slotText(day.free()));
            }
        } else {
            sb.append(monthDay(days.get(0).date())).append('–')
                    .append(monthDay(days.get(days.size() - 1).date()))
                    .append("，每天 ").append(window).append(" 的空闲（会议时长 ").append(duration).append("）：");
            for (FreeTimeService.DayFreeTime day : days) {
                sb.append("\n• ").append(monthDay(day.date())).append("：");
                if (day.suggestions().isEmpty()) {
                    sb.append("没有 ").append(duration).append("以上的连续空闲");
                } else {
                    sb.append("空闲 ").append(slotText(day.free()))
                            .append("；建议 ").append(suggestText(day.suggestions())).append(" 开会");
                }
            }
        }
        if (days.size() == 1 && !days.get(0).suggestions().isEmpty()) {
            sb.append("\n建议 ").append(suggestText(days.get(0).suggestions()))
                    .append('（').append(duration).append("）开会。");
        }
        String busy = busyText(days);
        if (!busy.isEmpty()) {
            sb.append('\n').append(busy);
        }
        if (!report.untimedSchedules().isEmpty()) {
            sb.append("\n另有 ").append(report.untimedSchedules().size())
                    .append(" 项没有具体时间的日程未计入占用：")
                    .append(cappedJoin(report.untimedSchedules())).append('。');
        }
        sb.append("\n回复「安排").append(relativeDay(days.get(0).date(), today)).append("10点开会」即可创建日程。");
        return sb.toString();
    }

    /** 占用条目：HH:mm 标题；单日不带日期，多日带上「M月d日」前缀，最多 5 条 */
    private String busyText(List<FreeTimeService.DayFreeTime> days) {
        boolean multiDay = days.size() > 1;
        List<String> listed = new ArrayList<>();
        int total = 0;
        for (FreeTimeService.DayFreeTime day : days) {
            for (FreeTimeService.BusyBlock block : day.busy()) {
                total++;
                if (listed.size() < MAX_LISTED_ITEMS) {
                    listed.add((multiDay ? monthDay(day.date()) + " " : "")
                            + hm(block.start()) + " " + block.title());
                }
            }
        }
        if (listed.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("已占：").append(String.join("、", listed));
        if (total > listed.size()) {
            sb.append(" 等 ").append(total).append(" 项");
        }
        return sb.append('。').toString();
    }

    private String slotText(List<FreeTimeService.FreeSlot> slots) {
        List<String> parts = new ArrayList<>();
        for (FreeTimeService.FreeSlot slot : slots) {
            parts.add(hm(slot.start()) + "–" + hm(slot.end()));
        }
        return String.join("、", parts);
    }

    private String suggestText(List<FreeTimeService.Suggestion> slots) {
        List<String> parts = new ArrayList<>();
        for (FreeTimeService.Suggestion slot : slots) {
            parts.add(hm(slot.start()) + "–" + hm(slot.end()));
        }
        return String.join("、", parts);
    }

    /** 最多列 5 条，超出时用「等」收尾（数量已在句首说过，不重复） */
    private String cappedJoin(List<String> items) {
        List<String> listed = items.size() > MAX_LISTED_ITEMS
                ? items.subList(0, MAX_LISTED_ITEMS) : items;
        String joined = String.join("、", listed);
        return items.size() > MAX_LISTED_ITEMS ? joined + " 等" : joined;
    }

    private String durationText(int minutes) {
        return minutes >= 60 && minutes % 60 == 0 ? (minutes / 60) + " 小时" : minutes + " 分钟";
    }

    private String relativeDay(LocalDate date, LocalDate today) {
        long offset = ChronoUnit.DAYS.between(today, date);
        return switch ((int) offset) {
            case 0 -> "今天";
            case 1 -> "明天";
            case 2 -> "后天";
            case 3 -> "大后天";
            default -> monthDay(date);
        };
    }

    private String monthDay(LocalDate date) {
        return date.format(MONTH_DAY);
    }

    private String hm(LocalTime time) {
        return time.format(HH_MM);
    }

    private AgentDtos.AgentResult complete(AgentContext ctx, AgentDtos.AgentResult result) {
        // P0-B：SSE 的 complete 事件在 handler 里发出，多意图提示必须在这里就挂上，
        // 否则包一层引擎的 REST 返回值有提示、SSE 用户却看不到（finish 处再挂靠前缀幂等）。
        MultiIntentNotices.attach(ctx.getAlsoRequested(), result);
        ctx.emit("complete", result);
        return result;
    }
}
