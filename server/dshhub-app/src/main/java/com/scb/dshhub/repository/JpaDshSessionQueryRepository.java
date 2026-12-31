package com.scb.dshhub.repository;

import com.scb.dshhub.domain.dshaudit.DshSession;
import com.scb.dshhub.domain.user.UserAccount;
import com.scb.dshhub.dto.dshaudit.DshSessionListStatsResponse;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

@Repository
public class JpaDshSessionQueryRepository implements DshSessionQueryRepository {

    private final EntityManager entityManager;

    public JpaDshSessionQueryRepository(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public List<DshSession> search(String q, List<String> userIds, String parseStatus,
                                   Instant sessionStartFrom, Instant sessionStartTo, int page, int size) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaQuery<DshSession> query = builder.createQuery(DshSession.class);
        Root<DshSession> root = query.from(DshSession.class);
        query.select(root)
                .where(predicates(builder, root, q, userIds, parseStatus, sessionStartFrom, sessionStartTo))
                .orderBy(
                        builder.asc(builder.selectCase()
                                .when(root.get("firstTurnStartAt").isNull(), 1)
                                .otherwise(0)),
                        builder.desc(root.get("firstTurnStartAt")),
                        builder.desc(root.get("id")));
        TypedQuery<DshSession> typed = entityManager.createQuery(query);
        typed.setFirstResult(page * size);
        typed.setMaxResults(size);
        return typed.getResultList();
    }

    @Override
    public long count(String q, List<String> userIds, String parseStatus,
                      Instant sessionStartFrom, Instant sessionStartTo) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaQuery<Long> query = builder.createQuery(Long.class);
        Root<DshSession> root = query.from(DshSession.class);
        query.select(builder.count(root))
                .where(predicates(builder, root, q, userIds, parseStatus, sessionStartFrom, sessionStartTo));
        return entityManager.createQuery(query).getSingleResult();
    }

    @Override
    public DshSessionListStatsResponse stats(String q, List<String> userIds, String parseStatus,
                                             Instant sessionStartFrom, Instant sessionStartTo) {
        CriteriaBuilder builder = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> query = builder.createQuery(Object[].class);
        Root<DshSession> root = query.from(DshSession.class);
        query.multiselect(builder.count(root),
                        builder.countDistinct(root.get("userId")),
                        builder.coalesce(builder.sum(root.get("totalTokens")), 0L))
                .where(predicates(builder, root, q, userIds, parseStatus, sessionStartFrom, sessionStartTo));
        Object[] result = entityManager.createQuery(query).getSingleResult();
        return new DshSessionListStatsResponse(
                ((Number) result[0]).longValue(),
                ((Number) result[1]).longValue(),
                ((Number) result[2]).longValue());
    }

    @Override
    public Map<String, String> userDisplayNames(Collection<String> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        List<UserAccount> accounts = entityManager.createQuery(
                        "select u from UserAccount u where u.id in :ids", UserAccount.class)
                .setParameter("ids", userIds)
                .getResultList();
        Map<String, String> names = new HashMap<>();
        for (UserAccount account : accounts) {
            names.put(account.getId(), account.getDisplayName());
        }
        return names;
    }

    @Override
    public Optional<DshSession> findById(Long id) {
        return Optional.ofNullable(entityManager.find(DshSession.class, id));
    }

    private Predicate[] predicates(CriteriaBuilder builder, Root<DshSession> root,
                                   String q, List<String> userIds, String parseStatus,
                                   Instant sessionStartFrom, Instant sessionStartTo) {
        List<Predicate> predicates = new ArrayList<>();
        if (StringUtils.hasText(q)) {
            String normalized = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
            predicates.add(builder.or(
                    builder.like(builder.lower(root.get("title")), normalized),
                    builder.like(builder.lower(root.get("sessionId")), normalized)));
        }
        if (userIds != null && !userIds.isEmpty()) {
            predicates.add(root.get("userId").in(userIds));
        }
        if (StringUtils.hasText(parseStatus)) {
            predicates.add(builder.equal(root.get("parseStatus"), parseStatus.trim()));
        }
        if (sessionStartFrom != null) {
            predicates.add(builder.greaterThanOrEqualTo(root.get("firstTurnStartAt"), sessionStartFrom));
        }
        if (sessionStartTo != null) {
            predicates.add(builder.lessThanOrEqualTo(root.get("firstTurnStartAt"), sessionStartTo));
        }
        return predicates.toArray(Predicate[]::new);
    }
}
