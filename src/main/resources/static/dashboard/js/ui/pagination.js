import { escapeHtml } from "../core/formatters.js";

/**
 * Reusable Spring Data Pageable Pagination Controller (SRP / OCP).
 * Handles race-condition proof pagination requests, Khmer labels, and page numbers.
 */
export function createPaginationController({ containerId, onPageChange }) {
  let requestIdCounter = 0;
  let currentPage = 0;
  let pageSize = 10;
  let totalElements = 0;
  let totalPages = 1;

  function render({ number = 0, size = 10, totalElements: total = 0, totalPages: pages = 1 }) {
    currentPage = number;
    pageSize = size;
    totalElements = total;
    totalPages = Math.max(1, pages);

    const container = document.getElementById(containerId);
    if (!container) return;

    if (totalElements === 0) {
      container.innerHTML = `<div class="pagination-bar-inner"><span class="page-info">បង្ហាញ ០ នៃ ០ ជួរ</span></div>`;
      return;
    }

    const startItem = currentPage * pageSize + 1;
    const endItem = Math.min(totalElements, (currentPage + 1) * pageSize);

    // Build page number buttons (smart window around active page)
    const pageButtons = [];
    const maxVisible = 5;
    let startPage = Math.max(0, currentPage - Math.floor(maxVisible / 2));
    let endPage = Math.min(totalPages - 1, startPage + maxVisible - 1);

    if (endPage - startPage + 1 < maxVisible) {
      startPage = Math.max(0, endPage - maxVisible + 1);
    }

    if (startPage > 0) {
      pageButtons.push(`<button type="button" class="btn btn-sm page-num-btn" data-page="0">1</button>`);
      if (startPage > 1) {
        pageButtons.push(`<span class="page-ellipsis">…</span>`);
      }
    }

    for (let p = startPage; p <= endPage; p++) {
      const active = p === currentPage;
      pageButtons.push(
        `<button type="button" class="btn btn-sm page-num-btn ${active ? "btn-primary" : ""}" data-page="${p}" ${active ? 'aria-current="page"' : ""}>${p + 1}</button>`
      );
    }

    if (endPage < totalPages - 1) {
      if (endPage < totalPages - 2) {
        pageButtons.push(`<span class="page-ellipsis">…</span>`);
      }
      pageButtons.push(
        `<button type="button" class="btn btn-sm page-num-btn" data-page="${totalPages - 1}">${totalPages}</button>`
      );
    }

    const isFirst = currentPage <= 0;
    const isLast = currentPage >= totalPages - 1;

    container.innerHTML = `
      <div class="pagination-bar-inner">
        <div class="pagination-info">
          <span class="page-info">បង្ហាញ ${startItem}–${endItem} នៃ ${totalElements.toLocaleString()} ជួរ</span>
          <div class="page-size-selector">
            <span class="page-size-label">ជួរ/ទំព័រ:</span>
            <select class="page-size-select" data-page-size-select>
              <option value="10" ${pageSize === 10 ? "selected" : ""}>10</option>
              <option value="25" ${pageSize === 25 ? "selected" : ""}>25</option>
              <option value="50" ${pageSize === 50 ? "selected" : ""}>50</option>
            </select>
          </div>
        </div>
        <div class="pagination-controls">
          <button type="button" class="btn btn-sm prev-page-btn" ${isFirst ? "disabled" : ""} data-page="${currentPage - 1}">« ថយក្រោយ</button>
          <div class="page-numbers-group">${pageButtons.join("")}</div>
          <button type="button" class="btn btn-sm next-page-btn" ${isLast ? "disabled" : ""} data-page="${currentPage + 1}">បន្ទាប់ »</button>
        </div>
      </div>
    `;

    // Event handlers for buttons
    container.querySelector("[data-page-size-select]")?.addEventListener("change", (e) => {
      const nextSize = parseInt(e.target.value, 10) || 10;
      pageSize = nextSize;
      triggerPageChange(0, pageSize);
    });

    container.querySelectorAll("button[data-page]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const targetPage = parseInt(btn.dataset.page, 10);
        if (!isNaN(targetPage) && targetPage >= 0 && targetPage < totalPages && targetPage !== currentPage) {
          triggerPageChange(targetPage, pageSize);
        }
      });
    });
  }

  function triggerPageChange(page, size) {
    const currentReqId = ++requestIdCounter;
    onPageChange({ page, size, requestId: currentReqId });
  }

  return {
    render,
    getCurrentPage: () => currentPage,
    getPageSize: () => pageSize,
    resetToFirstPage: () => {
      currentPage = 0;
      return 0;
    },
    isLatestRequest: (reqId) => reqId === requestIdCounter,
    nextRequestId: () => ++requestIdCounter
  };
}
