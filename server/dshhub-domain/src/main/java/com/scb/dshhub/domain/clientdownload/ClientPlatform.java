package com.scb.dshhub.domain.clientdownload;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Clock;
import java.time.Instant;

/**
 * A platform offered on the landing download dropdown.
 *
 * <p>The id is assigned by the operator and never changes: it is part of the storage key and of
 * the front-end key, so renaming it would orphan existing packages. Display fields are free text
 * because platforms are data — adding "方德" must not require a release.
 */
@Entity
@Table(name = "client_platform")
public class ClientPlatform {

    @Id
    @Column(name = "id", length = 32, nullable = false)
    private String id;

    @Column(name = "label", length = 64, nullable = false)
    private String label;

    @Column(name = "requirement", length = 128, nullable = false)
    private String requirement;

    /** Contiguous order owned by the server; -1 marks a row that has not been placed yet. */
    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "created_by", length = 128)
    private String createdBy;

    @Column(name = "updated_by", length = 128)
    private String updatedBy;

    protected ClientPlatform() {
    }

    public ClientPlatform(String id, String label, String requirement, int sortOrder, String createdBy) {
        this.id = id;
        this.label = label;
        this.requirement = requirement;
        this.sortOrder = sortOrder;
        this.createdBy = createdBy;
        this.updatedBy = createdBy;
    }

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now(Clock.systemUTC());
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now(Clock.systemUTC());
    }

    public void rename(String label, String requirement, String updatedBy) {
        this.label = label;
        this.requirement = requirement;
        this.updatedBy = updatedBy;
    }

    public void placeAt(int sortOrder) {
        this.sortOrder = sortOrder;
    }

    public String getId() {
        return id;
    }

    public String getLabel() {
        return label;
    }

    public String getRequirement() {
        return requirement;
    }

    public int getSortOrder() {
        return sortOrder;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }
}
