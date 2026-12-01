import type { Page, Route } from '@playwright/test';

/**
 * 视觉回归的 API 桩：**不依赖后端、数据库或真实模型**。
 *
 * 为什么用桩而不是真后端：截图基线要能逐像素比较，任何随「今天」「随机 id」
 * 变化的数据都会让基线天天失效。这里把接口返回固定成一组可读的中文样例，
 * 时间由用例里的 `page.clock.setFixedTime()` 冻结，因此同一份代码任何时候
 * 截图都应当一致。
 *
 * 契约形状与 `src/types/*` 保持一致；页面若新增必填字段，先补这里再更新基线，
 * 否则截图会拍下错误边界（这本身也是一条有用的守门）。
 */

function ok(data: unknown) {
  return { status: 200, contentType: 'application/json', body: JSON.stringify({ code: 0, data }) };
}

const TRIPS = [
  {
    id: 1,
    name: '杭州周末',
    destination: '杭州',
    startDate: '2026-12-12',
    endDate: '2026-12-13',
    budget: 2400,
    partySize: 2,
    status: 'CONFIRMED',
    phase: 'UPCOMING',
    daysUntilStart: 21,
    createdAt: '2026-11-01T09:00:00',
  },
  {
    id: 2,
    name: '上海出差',
    destination: '上海',
    startDate: '2026-11-05',
    endDate: '2026-11-06',
    budget: 1800,
    partySize: 1,
    status: 'CONFIRMED',
    phase: 'PAST',
    daysUntilStart: null,
    createdAt: '2026-10-20T09:00:00',
  },
  {
    id: 3,
    name: '成都三日',
    destination: '成都',
    startDate: '2026-11-20',
    endDate: '2026-11-23',
    budget: 4200,
    partySize: 2,
    status: 'CONFIRMED',
    phase: 'ONGOING',
    daysUntilStart: null,
    createdAt: '2026-10-28T09:00:00',
  },
];

const ITEMS = [
  {
    id: 101,
    tripId: 1,
    dayIndex: 1,
    itemType: 'transport',
    title: '高铁 上海虹桥 → 杭州东',
    startTime: '09:10',
    endTime: '10:05',
    latitude: 30.29,
    longitude: 120.21,
    cost: 73,
    tags: ['高铁'],
    description: null,
    status: 'COMPLETED',
    startedAt: '2026-12-12T09:10:00',
    completedAt: '2026-12-12T10:05:00',
    visitedAt: '2026-12-12T10:05:00',
  },
  {
    id: 102,
    tripId: 1,
    dayIndex: 1,
    itemType: 'attraction',
    title: '西湖 · 断桥残雪',
    startTime: '11:00',
    endTime: '12:30',
    latitude: 30.26,
    longitude: 120.15,
    cost: 0,
    tags: ['户外', '免费'],
    description: '沿白堤步行到孤山，午前光线最好。',
    status: 'IN_PROGRESS',
    startedAt: '2026-12-12T11:00:00',
    completedAt: null,
    visitedAt: null,
  },
  {
    id: 103,
    tripId: 1,
    dayIndex: 1,
    itemType: 'restaurant',
    title: '楼外楼（孤山店）',
    startTime: '12:40',
    endTime: '13:40',
    latitude: 30.25,
    longitude: 120.14,
    cost: 180,
    tags: ['午餐', '杭帮菜'],
    description: null,
    status: 'PENDING',
    startedAt: null,
    completedAt: null,
    visitedAt: null,
  },
  {
    id: 104,
    tripId: 1,
    dayIndex: 2,
    itemType: 'hotel',
    title: '湖滨银泰附近民宿',
    startTime: '15:00',
    endTime: null,
    latitude: 30.25,
    longitude: 120.17,
    cost: 620,
    tags: ['住宿'],
    description: null,
    status: 'PENDING',
    startedAt: null,
    completedAt: null,
    visitedAt: null,
  },
];

const BUDGET_EXECUTION = {
  tripId: 1,
  tripName: '杭州周末',
  budget: 2400,
  planned: 873,
  actual: 253,
  remaining: 2147,
  variance: -620,
  executionRate: 0.29,
  overBudget: false,
  planOverBudget: false,
  categories: [
    { category: '交通', planned: 146, actual: 73, over: false },
    { category: '餐饮', planned: 360, actual: 180, over: false },
    { category: '住宿', planned: 620, actual: 0, over: false },
  ],
  daily: [
    { dayIndex: 1, planned: 253, actual: 253 },
    { dayIndex: 2, planned: 620, actual: 0 },
  ],
};

const ROUTE_LEGS = [
  {
    dayIndex: 1,
    sequence: 1,
    fromItemId: 101,
    toItemId: 102,
    fromTitle: '高铁 上海虹桥 → 杭州东',
    toTitle: '西湖 · 断桥残雪',
    fromLatitude: 30.29,
    fromLongitude: 120.21,
    toLatitude: 30.26,
    toLongitude: 120.15,
    distanceKm: 5.2,
    walkMinutes: 68,
    driveMinutes: 16,
    taxiCost: 22,
    source: 'estimated',
  },
];

/**
 * 视觉回归用的足迹：跨 2024–2026 三年，故意混合「行程同步留下的 NULL 字段」与手工填写，
 * 覆盖「待补省份」「未记花费」「停留未知」这些真实降级分支。日期写死，不随「今天」漂移。
 */
const FOOTPRINTS = [
  {
    id: 1,
    tripId: 1,
    cityName: '杭州',
    placeName: '西湖 · 苏堤春晓',
    latitude: 30.24,
    longitude: 120.14,
    visitedAt: '2026-10-02T15:20:00',
    note: '从断桥走到苏堤，傍晚起风了。',
    source: 'manual',
    province: '浙江省',
    district: '西湖区',
    stayDays: 2,
    companions: 1,
    transportMode: 'train',
    perCapitaCost: 680,
    photoCount: 3,
    coverThumbUrl: '/api/footprint-photos/11/raw?variant=thumb',
    tags: ['海边', '蜜月'],
    createdAt: '2026-10-03T09:00:00',
  },
  {
    id: 2,
    tripId: null,
    cityName: '大理',
    placeName: '大理古城',
    latitude: 25.69,
    longitude: 100.16,
    visitedAt: '2026-07-18T11:05:00',
    note: null,
    source: 'manual',
    province: '云南省',
    district: null,
    stayDays: 3,
    companions: 0,
    transportMode: 'flight',
    perCapitaCost: null,
    photoCount: 2,
    coverThumbUrl: '/api/footprint-photos/21/raw?variant=thumb',
    tags: ['亲子'],
    createdAt: '2026-07-19T10:00:00',
  },
  {
    id: 3,
    tripId: 3,
    cityName: '上海',
    placeName: '外滩',
    latitude: 31.24,
    longitude: 121.49,
    visitedAt: '2026-03-05T18:40:00',
    note: null,
    // 行程同步来源：省份、停留天数、同行人数、交通方式、花费都没有，保持 NULL 不猜
    source: 'itinerary',
    province: null,
    district: null,
    stayDays: null,
    companions: null,
    transportMode: null,
    perCapitaCost: null,
    photoCount: 0,
    createdAt: '2026-03-05T19:00:00',
  },
  {
    id: 4,
    tripId: null,
    cityName: '哈尔滨',
    placeName: '中央大街',
    latitude: 45.77,
    longitude: 126.62,
    visitedAt: '2025-12-24T19:10:00',
    note: '零下 21 度，糖葫芦冻得很硬。',
    source: 'manual',
    province: '黑龙江省',
    district: '道里区',
    stayDays: 1,
    companions: 2,
    transportMode: 'drive',
    perCapitaCost: 420,
    photoCount: 0,
    tags: ['出差'],
    createdAt: '2025-12-25T09:30:00',
  },
  {
    id: 5,
    tripId: null,
    cityName: '厦门',
    placeName: '鼓浪屿 · 日光岩',
    latitude: 24.45,
    longitude: 118.07,
    visitedAt: '2025-08-09T09:30:00',
    note: null,
    source: 'manual',
    province: '福建省',
    district: '思明区',
    stayDays: 2,
    companions: 3,
    transportMode: 'ship',
    perCapitaCost: 510,
    photoCount: 1,
    coverThumbUrl: '/api/footprint-photos/31/raw?variant=thumb',
    tags: ['蜜月'],
    createdAt: '2025-08-10T08:00:00',
  },
  {
    id: 6,
    tripId: null,
    cityName: '成都',
    placeName: '宽窄巷子',
    latitude: 30.66,
    longitude: 104.06,
    visitedAt: '2025-04-20T14:00:00',
    note: '茶馆里坐了一下午。',
    source: 'manual',
    province: '四川省',
    district: '青羊区',
    stayDays: null,
    companions: 1,
    transportMode: 'flight',
    perCapitaCost: 300,
    photoCount: 0,
    createdAt: '2025-04-21T09:00:00',
  },
  {
    id: 7,
    tripId: null,
    cityName: '西安',
    placeName: '西安城墙 · 永宁门',
    latitude: 34.25,
    longitude: 108.95,
    visitedAt: '2024-11-15T10:20:00',
    note: null,
    source: 'manual',
    province: '陕西省',
    district: '碑林区',
    stayDays: 2,
    companions: 0,
    transportMode: 'train',
    perCapitaCost: 260,
    photoCount: 0,
    createdAt: '2024-11-16T09:00:00',
  },
  {
    id: 8,
    tripId: null,
    cityName: '苏州',
    placeName: '平江路',
    latitude: 31.31,
    longitude: 120.63,
    visitedAt: '2024-05-03T16:45:00',
    note: '雨后的青石板反光，拍不出那种颜色。',
    source: 'manual',
    province: '江苏省',
    district: '姑苏区',
    stayDays: 1,
    companions: null,
    transportMode: 'walk',
    perCapitaCost: null,
    photoCount: 0,
    createdAt: '2024-05-04T10:00:00',
  },
];

const FOOTPRINT_YEARS = [
  { year: 2026, count: 3 },
  { year: 2025, count: 3 },
  { year: 2024, count: 2 },
];

/** 足迹统计（M3）：与 12-footprint 的演示足迹同量级，图表四张都有数据 */
const FOOTPRINT_STATS = {
  footprintCount: 8,
  cityCount: 5,
  provinceCount: 3,
  excludedCount: 1,
  totalMileageKm: 2764.3,
  totalCost: 6200,
  missingCostCount: 2,
  byProvince: [
    { province: '浙江省', footprintCount: 3, cityCount: 2 },
    { province: '四川省', footprintCount: 3, cityCount: 2 },
    { province: '北京市', footprintCount: 2, cityCount: 1 },
  ],
  byYear: [
    { year: 2026, footprintCount: 3, cost: 2600, missingCostCount: 1 },
    { year: 2025, footprintCount: 3, cost: 2400, missingCostCount: 0 },
    { year: 2024, footprintCount: 2, cost: 1200, missingCostCount: 1 },
  ],
  byTransport: [
    { transportMode: 'train', count: 4 },
    { transportMode: 'flight', count: 3 },
    { transportMode: 'unset', count: 1 },
  ],
};

/** 心愿单（V40）：三种状态各给数据，默认「待实现」页签只显示前两条 */
const WISHLISTS = [
  {
    id: 1,
    title: '去冰岛看极光',
    destination: '雷克雅未克',
    note: '冬天去，住一次玻璃屋。',
    targetYear: 2027,
    status: 'pending',
    footprintId: null,
    createdAt: '2026-11-20T09:00:00',
    fulfilledAt: null,
  },
  {
    id: 2,
    title: '去挪威看峡湾',
    destination: '奥斯陆',
    note: null,
    targetYear: null,
    status: 'pending',
    footprintId: null,
    createdAt: '2026-11-18T09:00:00',
    fulfilledAt: null,
  },
  {
    id: 3,
    title: '去京都看红叶',
    destination: '京都',
    note: '十一月去',
    targetYear: 2026,
    status: 'fulfilled',
    footprintId: 4,
    createdAt: '2026-01-05T09:00:00',
    fulfilledAt: '2026-11-15T18:00:00',
  },
  {
    id: 4,
    title: '去南美徒步',
    destination: '巴塔哥尼亚',
    note: null,
    targetYear: 2028,
    status: 'archived',
    footprintId: null,
    createdAt: '2026-02-01T09:00:00',
    fulfilledAt: null,
  },
];

/**
 * 卡片照片：三张纯色 PNG（体积 100 字节级、无外网依赖），按 id 循环取色。
 * 真照片会让基线依赖素材文件；纯色块足够验证「照片区占了多大、排了几张」。
 */
const PHOTO_TONES = [
  'iVBORw0KGgoAAAANSUhEUgAAAHgAAABaCAIAAAD8YgW4AAAAuklEQVR4nO3QAQkAIADAMPsHMYoRzGMLhTt4gLOx19SFxvODTwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnSrA7KgRfKcbPgqAAAAAElFTkSuQmCC',
  'iVBORw0KGgoAAAANSUhEUgAAAHgAAABaCAIAAAD8YgW4AAAAuUlEQVR4nO3QAQkAIADAMIPbwiYmtIXCHTzA2Zhr60Lj+cEngQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINutUBwuECh68GbfcAAAAASUVORK5CYII=',
  'iVBORw0KGgoAAAANSUhEUgAAAHgAAABaCAIAAAD8YgW4AAAAuUlEQVR4nO3QAQkAIADAMHNbwhrGtIXCHTzA2Vh76kLj+cEngQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINuhVo0K1Ag24FGnQr0KBbgQbdCjToVqBBtwINutUB0lBfWlotYagAAAAASUVORK5CYII=',
].map((base64) => Buffer.from(base64, 'base64'));

/** 各足迹挂几张照片：与 FOOTPRINTS 的 photoCount 一致 */
const PHOTO_IDS_BY_FOOTPRINT: Record<number, number[]> = {
  1: [11, 12, 13],
  2: [21, 22],
  5: [31],
};

function photosOf(footprintId: number) {
  return (PHOTO_IDS_BY_FOOTPRINT[footprintId] ?? []).map((id, index) => ({
    id,
    footprintId,
    originalName: `photo-${id}.png`,
    contentType: 'image/png',
    sizeBytes: 4096,
    sortOrder: index + 1,
    createdAt: '2026-10-02T15:30:00',
    url: `/api/footprint-photos/${id}/raw`,
    thumbUrl: `/api/footprint-photos/${id}/raw?variant=thumb`,
  }));
}

/** 列表桩：只实现页面用得到的 year / province / city / keyword 四种筛选，口径与后端一致 */
function matchFootprints(url: URL) {
  const year = url.searchParams.get('year');
  const province = url.searchParams.get('province');
  const city = url.searchParams.get('city');
  const keyword = url.searchParams.get('keyword')?.trim().toLowerCase();

  return FOOTPRINTS.filter((item) => {
    if (year && Number(item.visitedAt.slice(0, 4)) !== Number(year)) return false;
    if (province && item.province !== province) return false;
    if (city && item.cityName !== city) return false;
    if (keyword) {
      const haystack = [item.placeName, item.cityName, item.note]
        .filter((value): value is string => Boolean(value))
        .join(' ')
        .toLowerCase();
      if (!haystack.includes(keyword)) return false;
    }
    return true;
  });
}

export interface ApiMockOptions {
  /**
   * /trips/map 的行程是否已真实打卡。足迹页要看得到光点、连线与行程侧栏，
   * 而首页「我的足迹」现有基线锁的是「有计划、还没打卡」的空态——按页取不同的桩。
   */
  visitedTrips?: boolean;
}

/** 把 /api/** 全部接管；未列出的路径返回 data:null（调用方按缺失降级） */
export async function installApiMocks(page: Page, options: ApiMockOptions = {}): Promise<void> {
  await page.route('**/api/**', async (route: Route) => {
    const req = route.request();
    const url = new URL(req.url());
    const path = url.pathname.replace(/^\/api/, '');
    const method = req.method();

    if (method === 'GET' && path === '/auth/me') {
      return route.fulfill(
        ok({
          id: 1,
          username: 'demo',
          nickname: '旅行者',
          bio: '在路上，记录每一次出发。',
          avatarUrl: '/api/users/1/avatar/raw',
        }),
      );
    }
    if (method === 'GET' && path === '/trips/map') {
      return route.fulfill(
        ok(
          TRIPS.map((trip, index) => ({
            tripId: trip.id,
            name: trip.name,
            destination: trip.destination,
            status: trip.status,
            startDate: trip.startDate,
            endDate: trip.endDate,
            budget: trip.budget,
            lat: [30.25, 31.23, 30.57][index],
            lng: [120.15, 121.47, 104.06][index],
            phase: trip.phase,
            plannedPlaces: 4,
            // 前两个行程已真实打卡：足迹页才有城市光点与连线可拍
            visitedPlaces: options.visitedTrips && index > 0 ? 3 : 0,
            visited: options.visitedTrips === true && index > 0,
            actualRoute: [],
          })),
        ),
      );
    }
    if (method === 'GET' && path === '/trips') {
      return route.fulfill({
        ...ok(TRIPS),
        body: JSON.stringify({
          code: 0,
          data: TRIPS,
          pagination: { total: TRIPS.length, limit: 20, offset: 0, hasMore: false },
        }),
      });
    }
    if (method === 'GET' && path === '/trips/1') return route.fulfill(ok(TRIPS[0]));
    if (method === 'GET' && path === '/trips/1/itinerary') return route.fulfill(ok(ITEMS));
    if (method === 'GET' && path === '/trips/1/route-legs') return route.fulfill(ok(ROUTE_LEGS));
    if (method === 'GET' && path === '/trips/1/budget-execution') {
      return route.fulfill(ok(BUDGET_EXECUTION));
    }
    if (method === 'GET' && path === '/trips/1/review') {
      return route.fulfill(
        ok({
          tripId: 1,
          name: '杭州周末',
          destination: '杭州',
          startDate: '2026-12-12',
          endDate: '2026-12-13',
          totalDays: 2,
          phase: 'UPCOMING',
          totalItems: 4,
          completedItems: 1,
          skippedItems: 0,
          inProgressItems: 1,
          pendingItems: 2,
          completionRate: 0.25,
          plannedCost: 873,
          actualCost: 253,
          budget: 2400,
          variance: -620,
          overBudget: false,
          plannedPlaces: [],
          visitedPlaces: [],
          actualRoute: [],
          photoCount: 0,
          photos: [],
          events: [],
          modifications: [],
          memoCount: 0,
          scheduleCount: 0,
          aiSummary: null,
        }),
      );
    }
    if (method === 'GET' && path === '/expenses/overview') {
      return route.fulfill(
        ok({
          monthSpent: 860,
          byTrip: [{ tripId: 1, name: '杭州周末', spent: 860, budget: 2400 }],
        }),
      );
    }
    if (method === 'POST' && path === '/access-ticket') {
      return route.fulfill(
        ok({ ticket: 'visual-ticket', expiresInSeconds: 300, purpose: 'media-read' }),
      );
    }
    if (method === 'GET' && path === '/footprints/stats') {
      return route.fulfill(ok(FOOTPRINT_STATS));
    }
    if (method === 'GET' && path === '/footprints/years') {
      return route.fulfill(ok(FOOTPRINT_YEARS));
    }
    if (method === 'GET' && path === '/wishlist') {
      const status = url.searchParams.get('status');
      const rows = status ? WISHLISTS.filter((wish) => wish.status === status) : WISHLISTS;
      return route.fulfill(ok(rows));
    }
    if (method === 'GET' && path === '/tags') {
      // 标签联想：使用频次降序、同频按名称升序，最多 10 条（与后端口径一致）
      const keyword = url.searchParams.get('keyword')?.trim().toLowerCase();
      const all = [
        { id: 1, name: '蜜月', usageCount: 2 },
        { id: 2, name: '亲子', usageCount: 1 },
        { id: 3, name: '出差', usageCount: 1 },
        { id: 4, name: '海边', usageCount: 1 },
      ];
      const rows = keyword ? all.filter((tag) => tag.name.toLowerCase().includes(keyword)) : all;
      return route.fulfill(ok(rows.slice(0, 10)));
    }
    const rawPhoto = /^\/footprint-photos\/(\d+)\/raw$/.exec(path);
    if (method === 'GET' && rawPhoto) {
      const tone = PHOTO_TONES[Number(rawPhoto[1]) % PHOTO_TONES.length];
      return route.fulfill({ status: 200, contentType: 'image/png', body: tone });
    }
    const userAvatar = /^\/users\/(\d+)\/avatar\/raw$/.exec(path);
    if (method === 'GET' && userAvatar) {
      return route.fulfill({ status: 200, contentType: 'image/png', body: PHOTO_TONES[0] });
    }
    const photoList = /^\/footprints\/(\d+)\/photos$/.exec(path);
    if (method === 'GET' && photoList) {
      return route.fulfill(ok(photosOf(Number(photoList[1]))));
    }
    if (method === 'GET' && path === '/footprints') {
      const matched = matchFootprints(url);
      const limit = Number(url.searchParams.get('limit') ?? 20);
      const offset = Number(url.searchParams.get('offset') ?? 0);
      const items = matched.slice(offset, offset + limit);
      return route.fulfill({
        ...ok(items),
        body: JSON.stringify({
          code: 0,
          data: items,
          pagination: {
            total: matched.length,
            limit,
            offset,
            hasMore: offset + items.length < matched.length,
          },
        }),
      });
    }
    if (method === 'GET' && path === '/memos') {
      return route.fulfill(
        ok([
          { id: 1, content: '记得带充电宝', done: false, createdAt: '2026-11-20T08:00:00' },
          { id: 2, content: '提前值机', done: false, createdAt: '2026-11-21T08:00:00' },
        ]),
      );
    }
    if (method === 'GET' && path === '/schedule') return route.fulfill(ok([]));
    if (method === 'GET' && path === '/reminders') {
      return route.fulfill(
        ok({
          items: [],
          count: 0,
          serverTime: '2026-11-21T10:00:00',
        }),
      );
    }
    if (method === 'GET' && path === '/agent/runs') return route.fulfill(ok([]));
    if (method === 'GET' && path === '/system/status') {
      return route.fulfill(
        ok({
          llmConfigured: true,
          llmVerified: true,
          llmModel: 'deepseek-flash',
          llmHint: '已配置真实模型',
          amapConfigured: false,
          geoProvider: 'estimated',
          geoHint: '未配置地图 Key，使用本地估算',
          timezone: 'Asia/Shanghai',
          routeProvider: 'estimated',
          routeConfigured: false,
          routeHint: '未配置路线 Provider',
        }),
      );
    }
    if (method === 'GET' && path.startsWith('/knowledge')) return route.fulfill(ok([]));
    if (method === 'GET' && path.startsWith('/agent/plans/')) return route.fulfill(ok(null));

    // 其余接口一律「无数据」：页面必须走空状态，而不是崩到错误边界
    return route.fulfill(ok(null));
  });
}
