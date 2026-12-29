package com.ttladvisor.analysis.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.time.Instant;

/** 엔드포인트 결과 하나의 AI 설명. 끝난 분석의 값은 바뀌지 않으므로 한 번만 만든다. */
@Entity
@Table(name = "endpoint_explanation")
public class EndpointExplanation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "endpoint_result_id", nullable = false)
    private EndpointResult endpointResult;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String summary;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reasoning;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String caution;

    @Column(nullable = false, length = 100)
    private String model;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected EndpointExplanation() {
    }

    public EndpointExplanation(EndpointResult endpointResult, String summary, String reasoning, String caution,
                               String model, Instant createdAt) {
        this.endpointResult = endpointResult;
        this.summary = summary;
        this.reasoning = reasoning;
        this.caution = caution;
        this.model = model;
        this.createdAt = createdAt;
    }

    public String getSummary() {
        return summary;
    }

    public String getReasoning() {
        return reasoning;
    }

    public String getCaution() {
        return caution;
    }

    public String getModel() {
        return model;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
