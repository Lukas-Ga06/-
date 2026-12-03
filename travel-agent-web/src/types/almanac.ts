/**
 * 出发日黄历（SSE `plan_update` / `confirmation` 事件里的 `almanac` 字段）。
 *
 * 字段口径来自后端 `AlmanacInfo`（`docs/api/openapi.json` 同名 schema）。
 * 这里只描述消费侧契约：黄历只作传统文化参考，`suitable` / `unsuitable` 原样透传，
 * 前端不合并、不排序、不缩写成「吉 / 凶」判断；载荷的边界校验见 `lib/almanac.ts`。
 */
export interface AlmanacInfo {
  /** 公历日期（`YYYY-MM-DD`） */
  solarDate: string;
  /** 农历日期文本，如「二〇二六年十月廿五」 */
  lunarDate: string;
  /** 干支纪年 / 月 / 日，如「丙午年 己亥月 辛亥日」 */
  ganzhi?: string | null;
  /** 宜：后端原始词条，保持原顺序 */
  suitable?: string[] | null;
  /** 忌：后端原始词条，保持原顺序 */
  unsuitable?: string[] | null;
  /** 出行建议：后端只按宜/忌词条里是否出现「出行」判定，不代表可以据此择日 */
  travelAdvice?: string | null;
  /** 结果来源，如「lunar-java（本地计算）」 */
  source?: string | null;
  /** 固定提示语：卡片必须原样展示，不改写、不省略 */
  disclaimer?: string | null;
}
