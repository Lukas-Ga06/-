package com.travel.agent.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/** {@link FootprintTag} 的联合主键：JPA 要求可序列化且实现值语义的 equals/hashCode */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FootprintTagId implements Serializable {

    private Long footprintId;

    private Long tagId;
}