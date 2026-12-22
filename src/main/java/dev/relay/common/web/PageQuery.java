package dev.relay.common.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * Paging parameters shared by every list. The order is fixed, so clients can't sort by any column.
 */
public record PageQuery(
    @Min(0) @Max(PageQuery.MAX_PAGE) Integer page, @Min(1) @Max(100) Integer size) {

  /** Keeps {@code page * size} within the int range that JPA accepts as an offset. */
  static final int MAX_PAGE = 1_000_000;

  public PageQuery {
    page = page == null ? 0 : page;
    size = size == null ? 20 : size;
  }

  /** IDs are time-ordered, so sorting by ID gives newest first. */
  public Pageable newestFirst() {
    return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id"));
  }
}
