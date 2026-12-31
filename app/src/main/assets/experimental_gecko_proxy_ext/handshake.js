"use strict";

/**
 * Ample AutoPilot — Phase 4B.1 Privileged Extension Handshake Script
 *
 * Runs exclusively inside moz-extension://<uuid>/handshake.html (100% local, zero external
 * network egress). Reads the single-use nonce and sessionId issued by Kotlin, queries
 * browser.tabs.getCurrent() for this exact GeckoSession's tab metadata, and submits the
 * binding request to background.js where Gecko's trusted sender.tab.id is verified.
 */
(async function runSessionHandshake() {
  const statusEl = document.getElementById("status");
  const setStatus = (text) => {
    if (statusEl) {
      statusEl.textContent = text;
    }
  };

  try {
    const params = new URLSearchParams(window.location.search);
    const nonce = params.get("nonce") || "";
    const sessionId = params.get("session") || "";

    if (!nonce || !sessionId) {
      setStatus("Handshake error: missing nonce or session parameter.");
      return;
    }

    let currentTab = null;
    try {
      if (browser.tabs && browser.tabs.getCurrent) {
        currentTab = await browser.tabs.getCurrent();
      }
    } catch (_ignored) {
      currentTab = null;
    }

    const reportedTabId =
      currentTab && typeof currentTab.id === "number" ? currentTab.id : -1;
    const reportedCookieStoreId =
      currentTab && typeof currentTab.cookieStoreId === "string"
        ? currentTab.cookieStoreId
        : "";

    const reply = await browser.runtime.sendMessage({
      type: "poc_session_handshake",
      nonce: nonce,
      sessionId: sessionId,
      reportedTabId: reportedTabId,
      reportedCookieStoreId: reportedCookieStoreId
    });

    if (reply && reply.ok) {
      setStatus(
        `Session bound: ${sessionId} (tabId=${reply.tabId}, cookieStoreId=${reply.cookieStoreId || "none"})`
      );
    } else {
      const reason = reply && reply.reason ? reply.reason : "rejected by router";
      setStatus(`Handshake failed for ${sessionId}: ${reason}`);
    }
  } catch (err) {
    setStatus(`Handshake exception: ${err && err.message ? err.message : String(err)}`);
  }
})();
