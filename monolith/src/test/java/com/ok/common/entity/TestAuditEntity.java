package com.ok.common.entity;

import com.ok.common.jpa.entity.BaseTime;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "test_audit_entity")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TestAuditEntity extends BaseTime {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;

    TestAuditEntity(String name) {
        this.name = name;
    }

    void changeName(String name) {
        this.name = name;
    }
}