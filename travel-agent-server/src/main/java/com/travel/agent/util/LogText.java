package com.travel.agent.util;

/**
 * 用户可控文本进日志前的清洗：压平换行 + 截断。
 *
 * <p>为什么需要它：用户输入里的 {@code \r} / {@code \n} 会把一行日志伪造拆成多行
 * （日志注入，攻击者可借此伪造日志条目），其余控制字符同样会污染日志采集。
 * 高德地址、城市名、搜索关键词这类「原样进日志」的字段都必须先过这里。
 */
public final class LogText {

    /** 单条日志里的用户文本上限：足够排障，又不至于把日志行与采集管道撑爆 */
    private static final int MAX_LENGTH = 200;

    private LogText() {
    }

    /** 压平为单行（换行替换为空格）、去掉首尾空白并截断；null 归一为空串 */
    public static String line(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replace("\n", " ").replace("\r", " ").trim();
        return flat.length() <= MAX_LENGTH ? flat : flat.substring(0, MAX_LENGTH) + "…";
    }
}
