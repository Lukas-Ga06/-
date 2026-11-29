package com.travel.agent.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

/**
 * 照片文件的「事务提交后再删」语义（行程 / 足迹 / 日记三处共用）。
 *
 * <p>文件删除不可回滚：事务内先删文件，一旦后续 DB 操作失败回滚，行还在而文件已永久丢失
 * （不可逆裂图）。反过来先删行、提交后再删文件，最坏只会留下孤儿文件（可后台补偿清理），
 * 不会丢用户数据。删除失败只告警——DB 已提交，残留文件不影响功能，也不能再影响删除结果。
 */
final class PhotoFileDeletion {

    private static final Logger log = LoggerFactory.getLogger(PhotoFileDeletion.class);

    private PhotoFileDeletion() {
    }

    /**
     * 把「删这些文件」挂到当前事务提交之后；没有活动事务时直接执行
     * （保持方法被单独调用也能工作）。
     */
    static void afterCommit(PhotoStore store, List<String> storedNames) {
        if (storedNames == null || storedNames.isEmpty()) {
            return;
        }
        List<String> pending = List.copyOf(storedNames);
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deleteQuietly(store, pending);
                }
            });
        } else {
            deleteQuietly(store, pending);
        }
    }

    private static void deleteQuietly(PhotoStore store, List<String> storedNames) {
        for (String storedName : storedNames) {
            try {
                store.deleteQuietly(storedName);
            } catch (RuntimeException e) {
                log.warn("照片文件删除失败（元数据已删除，残留文件待清理）: {}", storedName, e);
            }
        }
    }
}