"use strict";

/**
 * Minimal session probe content script for Phase 4B GeckoView PoC.
 * Runs at document_start (including about:blank) to correlate the exact GeckoSession
 * (via session-scoped native message delegate) with WebExtension sender.tab.id and cookieStoreId
 * BEFORE any HTTP/HTTPS request leaves the device.
 */
(function () {
  const SESSION_BRIDGE_APP = "ample_poc_session_bridge";

  async function identifyAndBindSession() {
    let sessionId = null;
    try {
      const reply = await browser.runtime.sendNativeMessage(SESSION_BRIDGE_APP, {
        type: "identify_session"
      });
      if (reply && typeof reply.sessionId === "string" && reply.sessionId.length > 0) {
        sessionId = reply.sessionId;
      }
    } catch (_ignored) {
      // Fallback to query parameter if present on test harness URLs
      try {
        const href = window.location ? String(window.location.href || "") : "";
        const match = href.match(/ample_poc_session=([a-zA-Z0-9_-]+)/);
        if (match && match[1]) {
          sessionId = match[1];
        }
      } catch (_ignored2) {
        sessionId = null;
      }
    }

    try {
      await browser.runtime.sendMessage({
        type: "poc_session_handshake",
        sessionId: sessionId
      });
    } catch (_ignored) {
      // Non-fatal in restricted origins
    }
  }

  identifyAndBindSession();
})();
