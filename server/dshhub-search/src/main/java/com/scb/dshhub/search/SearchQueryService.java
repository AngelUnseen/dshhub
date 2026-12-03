package com.scb.dshhub.search;

/**
 * Read-side contract for executing searches against the configured search backend.
 */
public interface SearchQueryService {
    SearchResult search(SearchQuery query);
}
