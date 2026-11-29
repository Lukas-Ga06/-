import { useEffect, useMemo, useState } from 'react';
import {
  App,
  Button,
  Drawer,
  Empty,
  Input,
  InputNumber,
  List,
  Popconfirm,
  Select,
  Space,
  Tag,
} from 'antd';
import {
  ArrowDownOutlined,
  ArrowUpOutlined,
  DeleteOutlined,
  EnvironmentOutlined,
  PlusOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import {
  createTripCity,
  deleteTripCity,
  listTripCities,
  reorderTripCities,
} from '../../../api/city';
import { createTripPlace, deleteTripPlace, listTripPlaces, searchPlaces } from '../../../api/place';
import type { PlaceSuggestion, TripCity, TripPlace } from '../../../types/trip';
import './cityPlaceDrawer.css';

interface Props {
  tripId: number;
  open: boolean;
  onClose: () => void;
}

function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : '操作失败，请稍后重试';
}

function sourceLabel(source?: string | null): string {
  if (source === 'amap') return '高德';
  if (source === 'ai') return 'AI';
  if (source === 'migration') return '迁移';
  return '手工';
}

/**
 * 行程城市与地点管理（P0-2）。
 *
 * <p>城市是有序列表：排序用全量覆盖（上下移动后把完整 id 顺序交给后端），
 * 不用「挪一个 id」的局部接口，避免两个标签页并发时把顺序改乱。
 * 地点搜索依赖后端高德 POI；没有高德 Key 时后端返回空数组，这里退回手工录入。
 */
export default function CityPlaceDrawer({ tripId, open, onClose }: Props) {
  const { message } = App.useApp();
  const [cities, setCities] = useState<TripCity[]>([]);
  const [places, setPlaces] = useState<TripPlace[]>([]);
  const [loading, setLoading] = useState(false);

  const [cityName, setCityName] = useState('');
  const [startDay, setStartDay] = useState<number | null>(null);
  const [endDay, setEndDay] = useState<number | null>(null);
  const [selectedCityId, setSelectedCityId] = useState<number | null>(null);

  const [placeQuery, setPlaceQuery] = useState('');
  const [searching, setSearching] = useState(false);
  const [suggestions, setSuggestions] = useState<PlaceSuggestion[]>([]);
  const [manualName, setManualName] = useState('');
  const [manualAddress, setManualAddress] = useState('');
  const [addingPlace, setAddingPlace] = useState(false);

  useEffect(() => {
    if (!open) return;
    let cancelled = false;
    // eslint-disable-next-line react-hooks/set-state-in-effect -- 抽屉打开即从服务端拉取城市/地点，属于外部数据同步
    setLoading(true);
    Promise.all([listTripCities(tripId), listTripPlaces(tripId)])
      .then(([nextCities, nextPlaces]) => {
        if (cancelled) return;
        setCities(nextCities);
        setPlaces(nextPlaces);
      })
      .catch((error: unknown) => {
        if (!cancelled) message.error(errorMessage(error));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [open, tripId, message]);

  const reload = async (): Promise<void> => {
    const [nextCities, nextPlaces] = await Promise.all([
      listTripCities(tripId),
      listTripPlaces(tripId),
    ]);
    setCities(nextCities);
    setPlaces(nextPlaces);
  };

  const filteredPlaces = useMemo(
    () =>
      selectedCityId == null
        ? places
        : places.filter((place) => place.tripCityId === selectedCityId),
    [places, selectedCityId],
  );

  const selectedCity = cities.find((city) => city.id === selectedCityId) ?? null;

  const addCity = async () => {
    const name = cityName.trim();
    if (!name) {
      message.warning('请输入城市名');
      return;
    }
    try {
      await createTripCity(tripId, {
        cityName: name,
        startDay: startDay ?? undefined,
        endDay: endDay ?? undefined,
      });
      setCityName('');
      setStartDay(null);
      setEndDay(null);
      await reload();
      message.success('已添加城市');
    } catch (error: unknown) {
      message.error(errorMessage(error));
    }
  };

  const removeCity = async (cityId: number) => {
    try {
      await deleteTripCity(tripId, cityId);
      if (selectedCityId === cityId) setSelectedCityId(null);
      await reload();
      message.success('已删除城市，地点保留但不再归属该城市');
    } catch (error: unknown) {
      message.error(errorMessage(error));
    }
  };

  const moveCity = async (index: number, delta: number) => {
    const target = index + delta;
    if (target < 0 || target >= cities.length) return;
    const next = [...cities];
    [next[index], next[target]] = [next[target], next[index]];
    try {
      const ordered = await reorderTripCities(
        tripId,
        next.map((city) => city.id),
      );
      setCities(ordered);
    } catch (error: unknown) {
      message.error(errorMessage(error));
    }
  };

  const runSearch = async () => {
    const keyword = placeQuery.trim();
    if (keyword.length < 2) {
      setSuggestions([]);
      message.info('至少输入 2 个字再搜索');
      return;
    }
    setSearching(true);
    try {
      setSuggestions(await searchPlaces(keyword, selectedCity?.cityName, 10));
    } catch (error: unknown) {
      message.error(errorMessage(error));
    } finally {
      setSearching(false);
    }
  };

  const addSuggestion = async (suggestion: PlaceSuggestion) => {
    setAddingPlace(true);
    try {
      await createTripPlace(tripId, {
        tripCityId: selectedCityId ?? undefined,
        poiId: suggestion.poiId,
        name: suggestion.name,
        address: suggestion.address ?? undefined,
        latitude: suggestion.latitude ?? undefined,
        longitude: suggestion.longitude ?? undefined,
        source: 'amap',
      });
      await reload();
      message.success(`已添加「${suggestion.name}」`);
    } catch (error: unknown) {
      message.error(errorMessage(error));
    } finally {
      setAddingPlace(false);
    }
  };

  const addManualPlace = async () => {
    const name = manualName.trim();
    if (!name) {
      message.warning('请输入地点名称');
      return;
    }
    setAddingPlace(true);
    try {
      await createTripPlace(tripId, {
        tripCityId: selectedCityId ?? undefined,
        name,
        address: manualAddress.trim() || undefined,
        source: 'manual',
      });
      setManualName('');
      setManualAddress('');
      await reload();
      message.success('已添加地点');
    } catch (error: unknown) {
      message.error(errorMessage(error));
    } finally {
      setAddingPlace(false);
    }
  };

  const removePlace = async (placeId: number) => {
    try {
      await deleteTripPlace(placeId);
      await reload();
      message.success('已删除地点');
    } catch (error: unknown) {
      message.error(errorMessage(error));
    }
  };

  return (
    <Drawer title="城市与地点" open={open} onClose={onClose} width={560} loading={loading}>
      <div className="city-place-section">
        <div className="city-place-head">
          <b>城市顺序</b>
          <span className="city-place-hint">按实际行程顺序排列，可设置停留天</span>
        </div>
        <Space.Compact style={{ width: '100%', marginBottom: 8 }}>
          <Input
            placeholder="城市名，例如 杭州"
            value={cityName}
            onChange={(e) => setCityName(e.target.value)}
            onPressEnter={() => void addCity()}
          />
          <InputNumber
            min={1}
            placeholder="起始天"
            value={startDay}
            onChange={(value) => setStartDay(value)}
            style={{ width: 92 }}
          />
          <InputNumber
            min={1}
            placeholder="结束天"
            value={endDay}
            onChange={(value) => setEndDay(value)}
            style={{ width: 92 }}
          />
          <Button type="primary" icon={<PlusOutlined />} onClick={() => void addCity()}>
            添加
          </Button>
        </Space.Compact>

        {cities.length === 0 ? (
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="还没有城市，先添加一个" />
        ) : (
          <List
            size="small"
            dataSource={cities}
            renderItem={(city, index) => (
              <List.Item
                actions={[
                  <Button
                    key="up"
                    type="text"
                    size="small"
                    icon={<ArrowUpOutlined />}
                    aria-label={`上移 ${city.cityName}`}
                    disabled={index === 0}
                    onClick={() => void moveCity(index, -1)}
                  />,
                  <Button
                    key="down"
                    type="text"
                    size="small"
                    icon={<ArrowDownOutlined />}
                    aria-label={`下移 ${city.cityName}`}
                    disabled={index === cities.length - 1}
                    onClick={() => void moveCity(index, 1)}
                  />,
                  <Popconfirm
                    key="delete"
                    title="删除城市？"
                    description="城市下的地点会保留，但不再归属该城市。"
                    okText="删除"
                    cancelText="取消"
                    onConfirm={() => void removeCity(city.id)}
                  >
                    <Button
                      type="text"
                      danger
                      size="small"
                      icon={<DeleteOutlined />}
                      aria-label={`删除 ${city.cityName}`}
                    />
                  </Popconfirm>,
                ]}
              >
                <List.Item.Meta
                  avatar={<Tag color="blue">{city.sortOrder}</Tag>}
                  title={city.cityName}
                  description={
                    city.startDay != null || city.endDay != null
                      ? `第 ${city.startDay ?? '?'} - ${city.endDay ?? '?'} 天`
                      : '未设置停留天'
                  }
                />
              </List.Item>
            )}
          />
        )}
      </div>

      <div className="city-place-section">
        <div className="city-place-head">
          <b>地点</b>
          <span className="city-place-hint">搜索高德 POI 或手工添加</span>
        </div>
        <Select
          allowClear
          style={{ width: '100%', marginBottom: 8 }}
          placeholder="全部城市"
          value={selectedCityId}
          onChange={(value) => setSelectedCityId(value ?? null)}
          options={cities.map((city) => ({ value: city.id, label: city.cityName }))}
        />
        <Space.Compact style={{ width: '100%', marginBottom: 8 }}>
          <Input
            placeholder="搜索地点，例如 西湖"
            value={placeQuery}
            onChange={(e) => setPlaceQuery(e.target.value)}
            onPressEnter={() => void runSearch()}
          />
          <Button icon={<SearchOutlined />} loading={searching} onClick={() => void runSearch()}>
            搜索
          </Button>
        </Space.Compact>

        {suggestions.length > 0 && (
          <List
            size="small"
            bordered
            style={{ marginBottom: 8 }}
            dataSource={suggestions}
            renderItem={(suggestion) => (
              <List.Item
                actions={[
                  <Button
                    key="add"
                    size="small"
                    type="link"
                    disabled={addingPlace}
                    onClick={() => void addSuggestion(suggestion)}
                  >
                    添加
                  </Button>,
                ]}
              >
                <List.Item.Meta
                  avatar={<EnvironmentOutlined />}
                  title={suggestion.name}
                  description={suggestion.address || '高德未返回地址'}
                />
              </List.Item>
            )}
          />
        )}

        <Space.Compact style={{ width: '100%', marginBottom: 8 }}>
          <Input
            placeholder="手工地点名"
            value={manualName}
            onChange={(e) => setManualName(e.target.value)}
          />
          <Input
            placeholder="地址（可选）"
            value={manualAddress}
            onChange={(e) => setManualAddress(e.target.value)}
          />
          <Button type="dashed" disabled={addingPlace} onClick={() => void addManualPlace()}>
            手工添加
          </Button>
        </Space.Compact>

        {filteredPlaces.length === 0 ? (
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="还没有地点" />
        ) : (
          <List
            size="small"
            dataSource={filteredPlaces}
            renderItem={(place) => (
              <List.Item
                actions={[
                  <Popconfirm
                    key="delete"
                    title="删除地点？"
                    description="已关联的行程项与照片会保留，但不再指向该地点。"
                    okText="删除"
                    cancelText="取消"
                    onConfirm={() => void removePlace(place.id)}
                  >
                    <Button
                      type="text"
                      danger
                      size="small"
                      icon={<DeleteOutlined />}
                      aria-label={`删除 ${place.name}`}
                    />
                  </Popconfirm>,
                ]}
              >
                <List.Item.Meta
                  avatar={<EnvironmentOutlined />}
                  title={
                    <span>
                      {place.name} <Tag>{sourceLabel(place.source)}</Tag>
                    </span>
                  }
                  description={place.address || '未填写地址'}
                />
              </List.Item>
            )}
          />
        )}
      </div>
    </Drawer>
  );
}
