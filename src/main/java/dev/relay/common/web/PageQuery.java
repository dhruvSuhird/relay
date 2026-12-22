package dev.relay.common.web;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * Paging parameters shared by every list. The order is fixed, so clients can't sort by any column.
 */
public record PageQuery(@Min(0) Integer page, @Min(1) @Max(100) Integer size) {

  public PageQuery {
    page = page == null ? 0 : page;
    size = size == null ? 20 : size;
  }

  /** IDs are time-ordered, so sorting by ID gives newest first. */
  public Pageable newestFirst() {
    return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id"));
  }
}
