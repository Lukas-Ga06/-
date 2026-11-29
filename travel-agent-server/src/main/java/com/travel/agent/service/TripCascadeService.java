package com.travel.agent.service;

import com.travel.agent.repository.ExpenseRepository;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.ItineraryItemRepository;
import com.travel.agent.repository.MemoRepository;
import com.travel.agent.repository.OperationHistoryRepository;
import com.travel.agent.repository.ScheduleItemRepository;
import com.travel.agent.repository.TravelDiaryRepository;
import com.travel.agent.repository.TripBudgetRepository;
import com.travel.agent.repository.TripCityRepository;
import com.travel.agent.repository.TripEventRepository;
import com.travel.agent.repository.TripPlaceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 删行程时的子表级联清理（同一事务，由 {@link TripService#delete} 调用）。
 *
 * <p>为什么单独一个类：行程删除需要清理 10 张子表 + 解绑 2 张「行程解耦」表，
 * 全部塞进 {@code TripService} 会让它的构造依赖远超 12 个的红线；抽出来之后
 * {@code TripService.delete} 的公开签名与语义不变，级联顺序集中在这里维护。
 *
 * <p>口径（与 V35/V36 一脉相承）：
 * <ul>
 *   <li>子表（照片 / 账单 / 历史 / 行程项 / 事件 / 日程 / 备忘 / 地点 / 城市 / 分类预算）
 *       属于行程私有数据，随行程删除；地点必须先于城市删，避免留下指向已删城市的行。</li>
 *   <li>足迹与日记是「行程解耦」的用户数据，只把 {@code trip_id} 置空、正文与照片全部保留
 *       （删一条行程记录不该抹掉「去过」和写下的回顾）。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class TripCascadeService {

    /** 照片元数据 + 文件（文件删除在事务提交后） */
    private final TripPhotoCleanupService tripPhotoCleanupService;
    private final ExpenseRepository expenseRepository;
    private final OperationHistoryRepository operationHistoryRepository;
    private final ItineraryItemRepository itineraryItemRepository;
    private final TripEventRepository tripEventRepository;
    private final ScheduleItemRepository scheduleItemRepository;
    private final MemoRepository memoRepository;
    private final TripPlaceRepository tripPlaceRepository;
    private final TripCityRepository tripCityRepository;
    private final TripBudgetRepository tripBudgetRepository;
    /** P1-1：删行程保留足迹，只解绑 trip_id */
    private final FootprintRepository footprintRepository;
    /** P1-1：删行程保留日记，只解绑 trip_id */
    private final TravelDiaryRepository travelDiaryRepository;

    /** 删除行程的全部子表行并解绑足迹/日记；调用方必须先 getOwned 校验归属 */
    @Transactional
    public void deleteChildren(Long tripId) {
        tripPhotoCleanupService.deleteTripPhotos(tripId);
        expenseRepository.deleteByTripId(tripId);
        operationHistoryRepository.deleteByTripId(tripId);
        itineraryItemRepository.deleteByTripId(tripId);
        tripEventRepository.deleteByTripId(tripId);
        scheduleItemRepository.deleteByTripId(tripId);
        memoRepository.deleteByTripId(tripId);
        // V33：先删地点再删城市（地点可能挂城市，反过来会留下指向已删城市的行）
        tripPlaceRepository.deleteByTripId(tripId);
        tripCityRepository.deleteByTripId(tripId);
        tripBudgetRepository.deleteByTripId(tripId);
        // P1-1：足迹与日记保留（用户数据），只解绑行程
        footprintRepository.clearTripId(tripId);
        travelDiaryRepository.clearTripId(tripId);
    }
}