package com.travel.agent.service;

import com.travel.agent.entity.Footprint;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
class FootprintBulkWriter {

    private static final int BATCH_SIZE = 500;
    private static final String INSERT_SQL = """
            INSERT INTO footprint (trip_id, city_name, place_name, latitude, longitude, visited_at,
                                   note, province, district, stay_days, companions, transport_mode, per_capita_cost,
                                   user_id, source, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private static final String UPDATE_SQL = """
            UPDATE footprint
               SET trip_id = ?, city_name = ?, place_name = ?, latitude = ?, longitude = ?, visited_at = ?,
                   note = ?, province = ?, district = ?, stay_days = ?, companions = ?, transport_mode = ?,
                   per_capita_cost = ?
             WHERE user_id = ? AND id = ?
            """;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    long insert(Footprint row) {
        row.prePersist();
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(INSERT_SQL, Statement.RETURN_GENERATED_KEYS);
            bindFields(statement, row);
            statement.setLong(14, row.getUserId());
            statement.setString(15, row.getSource());
            statement.setObject(16, row.getCreatedAt());
            return statement;
        }, key);
        Number id = key.getKey();
        if (id == null) {
            throw new IllegalStateException("足迹写入后数据库未返回主键");
        }
        return id.longValue();
    }

    void update(List<Footprint> rows) {
        jdbc.batchUpdate(UPDATE_SQL, rows, BATCH_SIZE, (statement, row) -> {
            bindFields(statement, row);
            statement.setLong(14, row.getUserId());
            statement.setLong(15, row.getId());
        });
    }

    void writeTags(List<Long> updatedIds, Map<Long, List<Long>> tagIdsByFootprint) {
        for (int start = 0; start < updatedIds.size(); start += BATCH_SIZE) {
            List<Long> batch = updatedIds.subList(start, Math.min(start + BATCH_SIZE, updatedIds.size()));
            namedJdbc.update("DELETE FROM footprint_tag WHERE footprint_id IN (:ids)", Map.of("ids", batch));
        }
        Collection<TagLink> links = tagIdsByFootprint.entrySet().stream()
                .flatMap(entry -> entry.getValue().stream().map(tagId -> new TagLink(entry.getKey(), tagId)))
                .toList();
        jdbc.batchUpdate("INSERT INTO footprint_tag (footprint_id, tag_id) VALUES (?, ?)",
                links, BATCH_SIZE, (statement, link) -> {
                    statement.setLong(1, link.footprintId());
                    statement.setLong(2, link.tagId());
                });
    }

    private static void bindFields(PreparedStatement statement, Footprint row) throws SQLException {
        statement.setObject(1, row.getTripId());
        statement.setString(2, row.getCityName());
        statement.setString(3, row.getPlaceName());
        statement.setObject(4, row.getLatitude());
        statement.setObject(5, row.getLongitude());
        statement.setObject(6, row.getVisitedAt());
        statement.setString(7, row.getNote());
        statement.setString(8, row.getProvince());
        statement.setString(9, row.getDistrict());
        statement.setObject(10, row.getStayDays());
        statement.setObject(11, row.getCompanions());
        statement.setString(12, row.getTransportMode());
        statement.setBigDecimal(13, row.getPerCapitaCost());
    }

    private record TagLink(Long footprintId, Long tagId) {
    }
}
