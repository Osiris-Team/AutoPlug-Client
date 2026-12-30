# AutoPlug-Client Agent Guidelines

## Connection Layer — Strict Engineering & Verification Protocol (CRITICAL)

The Netty connection layer (`ConMain`, `DefaultConnection`, `NettyUtils`, `ConAutoPlugConsoleSend`, `ConAutoPlugConsoleReceive`, `ConSystemConsoleSend`, `ConSystemConsoleReceive`, `ConSendPublicDetails`, `ConSendPrivateDetails`, `ConFileManager`, `ConPluginsUpdateResult`, `ConModsUpdateResult`, `ConServerSoftware`, and `.con info` / `.con reload` in `Commands`) is **mission-critical infrastructure**. Ad-hoc edits, guessed logic changes, or unverified patches are strictly forbidden.

### Mandatory Rules Before & During Any Connection Change

1. **Always Inspect Both Sides of the Wire First:**
   - Before modifying ANY connection, handshake, heartbeat, reconnect, framing, or `.con info` code in `AutoPlug-Client`, you MUST read the paired server classes in `AutoPlug-Full` (`ClientAuthenticator`, `MainConnection`, `SecondaryConnection`, `DdosProtector`, and the matching server `Con*` class) and verify the exact byte-level wire contract and lifecycle end-to-end.
2. **Preserve Strict Cross-Version Wire Compatibility:**
   - Every change to `ConMain` heartbeats, auth handshakes, or command wire formats MUST remain 100% compatible with both older and newer `AutoPlug-Web` servers (e.g., `0x00` inactive, `0x01` legacy active, `0x80 | missingMask` bitmask active) and MUST be covered by compatibility tests.
   - Maintain Java 9 source compatibility (`-source 9` in `pom.xml`; no Java 16+ pattern-matching `instanceof` or records).
3. **Hard Concurrency, Lifecycle & Anti-Desync Invariants:**
   - **Never block Netty's shared 2-thread EventLoop (`DefaultConnection.GROUP`):** Never call `synchronized` `close()`, `open()`, `scheduleReconnect()`, YAML config I/O (`CONFIG_IO_LOCK`), `MineStat`, or OSHI blocking probes on EventLoop threads — always dispatch onto `DefaultConnection.exec`.
   - **Prevent orphaned/half-open sockets across `ConMain` reconnects:** `ConMain.open()` MUST tear down orphaned temporary secondary connections before opening a new `MainConnection` and advance `mainSessionEpoch` so stale secondary sockets from a prior session can NEVER survive and cause `.con info` vs AutoPlug-Web divergence.
   - **Server-guided reconciliation for silent sockets:** Idle/silent secondary channels (`ConAutoPlugConsoleReceive`, `ConSystemConsoleSend`, `ConSystemConsoleReceive`, `ConFileManager`) can become half-open behind NAT/firewalls while still reporting local `chActive`. `ConMain` MUST reconcile AutoPlug-Web's heartbeat `missingMask` and force-reopen stale half-open sockets while strictly respecting `disabledInConfig` (zero reconnect churn for disabled `web.yml` features) and post-auth grace / cooldown limits.
   - **Truthful connection status & clean failures:** `DefaultConnection.isConnected()` MUST require completed authentication (`authenticated == true`); any non-zero auth `errorCode` MUST close the channel immediately; failed/throttled channels MUST NOT spawn competing reconnect threads; outbound `writeAndFlush` calls on secondary streams MUST attach `ChannelFutureListener.CLOSE_ON_FAILURE`; `.con info` MUST truthfully surface `auth`, `localPort`, `disabledInConfig`, and `SERVER_REPORTS_OFFLINE`.
   - **Safe logging:** Connection lifecycle code (`DefaultConnection`, `ConMain`) MUST use null-safe `AL` helpers (`safeDebug`/`safeInfo`/`safeWarn`) so early startup or headless tests never throw `NullPointerException` when `LogFileWriter.BUFFERED_WRITER` is uninitialized.
4. **Reproduce-First & Real TCP Stability Tests Are Mandatory:**
   - **Bug fixes require exact reproduction proof:** Every connection bug fix MUST include a real Netty loopback TCP integration test (`NioServerSocketChannel` + `NioSocketChannel`) that reproduces the exact broken scenario (e.g., silent half-open socket desync, `ConMain` reconnect with orphaned temp channels, NAT drop without FIN, throttle backoff, duplicate-key conflict) and proves the fix resolves it.
   - **Stability & multi-cycle verification:** Every connection change MUST verify stability across repeated reconnects, `active=true/false` user-session churn cycles, concurrent parallel secondary startups, disabled-config isolation, and clean shutdown (no leaked reconnect threads or lingering active channels).
5. **Mandatory Cross-Repo Verification Gate:**
   - Never declare a connection change complete until the full connection test suites pass in **BOTH** repositories (`AutoPlug-Client`: `ConnectionEndToEndStressTest`, `ConMainStabilityIntegrationTest`, `ConnectionReconnectTest`, `DefaultConnectionAuthTest`, `ConSystemConsoleReceiveTest`; `AutoPlug-Full`: `MainConnectionProtocolRegressionTest`, `ClientAuthenticatorDuplicateIntegrationTest`, `DdosProtectorAndConsoleStatsTest`, `ConnectionStabilityIntegrationTest`).
   - Also keep `RELEASE_NOTES.md` updated per `.agents/rules/release-notes.md`.
