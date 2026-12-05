# Security Summary

**Reviewed Files**: 14
**Issues Resolved**: 6

### Issues Resolved
| Area | File | Line | What Was Happening | Impact | Status | How It Was Fixed |
|---|---|---|---|---|---|---|
| Outbound URL & Internal Network Exposure | `DownloadProber.kt`, `HlsAndSplitTransferExecutor.kt`, `MediaLinkResolver.kt`, `MultiSegmentDownloadEngine.kt`, `MediaSniffer.kt` | 29, 260, 40, 130, 32 | Download, probe, and JS-bridge handlers only checked for `http://` or `https://` prefixes without blocking loopback, private LAN ranges, or cloud metadata IPs. | High | Fixed | Added `UrlSecurityValidator` syntax + DNS address checks across all network entry points and bound a custom `Dns` filter to the shared `OkHttpClient` to block restricted addresses even across redirects. |
| WebView File & Content Access Exposure | `BrowserScreen.kt`, `DiscoverScreen.kt` | 457, 2033 | JavaScript-enabled WebViews relied on default file/content access settings while loading untrusted third-party web pages. | Medium | Fixed | Explicitly disabled `allowFileAccess`, `allowContentAccess`, `allowFileAccessFromFileURLs`, `allowUniversalAccessFromFileURLs`, and geolocation, and enforced `UrlSecurityValidator` in `shouldOverrideUrlLoading`. |
| XML External Entity Processing | `ManifestParser.kt`, `YouTubePublicFeedProvider.kt` | 222, 138 | DASH `.mpd` XML parsing did not disable `DOCTYPE` or external entities on `DocumentBuilderFactory`. | Medium | Fixed | Enabled secure XML processing and explicitly disallowed `DOCTYPE`, external general/parameter entities, external DTD loading, and entity expansion in both XML parsers. |
| Path Traversal & Storage Confinement | `FormatUtils.kt`, `StorageExporter.kt`, `MultiSegmentDownloadEngine.kt` | 50, 23, 313 | `sanitizeFileName` left `..` sequences intact and temp/work directories lacked canonical parent boundary verification. | Medium | Fixed | Stripped directory segments, `..` sequences, and leading dots in `sanitizeFileName`, and added `resolveConfinedFile` / `isConfinedPartialFile` canonical boundary checks in `StorageExporter`. |
| Device Backup Data Exposure | `AndroidManifest.xml` | 13 | `android:allowBackup="true"` permitted device backups of internal Room tables containing session headers and download history. | Medium | Fixed | Set `android:allowBackup="false"` in `AndroidManifest.xml`. |
| Intent URI Scheme Validation | `FileIntentHelper.kt` | 9 | External open/share helpers passed unvalidated URI schemes directly into `Intent.ACTION_VIEW` and `Intent.ACTION_SEND`. | Low | Fixed | Restricted external file intents strictly to `content://` URIs backed by MediaStore or `FileProvider`. |

### Safeguards Verified
| Area | File | How It's Protected |
|---|---|---|
| Scoped Storage & Permissions | `StorageExporter.kt`, `AndroidManifest.xml` | Uses zero-permission scoped MediaStore writes (`MediaStore.Downloads`) and app-private `FileProvider` URIs without broad external storage permissions. |
| Local Database Persistence | `GnDatabase.kt`, `DownloadDao.kt` | Uses parameterized Room DAO queries for all task, segment, and sniffer history operations. |
| Clean File Export | `StorageExporter.kt` | Writes completed transfers through `IS_PENDING` MediaStore transactions and deletes temporary staging files on completion or failure. |

---

## PoC Verification

### 1. Outbound Metadata & Loopback Request Blocking
#### Summary
| Field | Value |
|---|---|
| Issue Type | Unrestricted Outbound Fetch to Internal Network |
| Impact | High |
| Affected File | `app/src/main/java/com/example/security/UrlSecurityValidator.kt`, `app/src/main/java/com/example/download/DownloadProber.kt:29` |
| Test Scenario | `http://169.254.169.254/latest/meta-data/` or `http://127.0.0.1:8080/secret.mp4` submitted via Add Download sheet, Browser JS bridge, or DASH `<BaseURL>` |

#### How It Was Fixed
Added `UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly` and `isSafeNetworkTarget`, plus a DNS filter on the shared `OkHttpClient` that rejects loopback, link-local, multicast, CGNAT, and private IPv4/IPv6 ranges before opening sockets.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | Test URL enters `DownloadProber.probe`, `GnMediaJsBridge.reportMedia`, or `ManifestParser.resolveRelativeUrl` | Input enters validation boundary |
| 2 | Reaches `UrlSecurityValidator.isSafeExternalHttpUrlSyntaxOnly` and `isRestrictedInetAddress` | Matches link-local `169.254.*` / loopback `127.*` and returns `false` |
| 3 | Download/probe aborts immediately with `"Only public HTTP and HTTPS URLs are supported."` | **Handled Safely** |

### 2. Path Traversal in Exported Filenames
#### Summary
| Field | Value |
|---|---|
| Issue Type | Filename Path Traversal |
| Impact | Medium |
| Affected File | `app/src/main/java/com/example/util/FormatUtils.kt:50`, `app/src/main/java/com/example/download/StorageExporter.kt:23` |
| Test Scenario | Server `Content-Disposition` or user custom filename supplies `../../etc/passwd` or `..` |

#### How It Was Fixed
`FormatUtils.sanitizeFileName` strips directory paths, replaces `..` sequences and control characters, trims leading dots, and `StorageExporter.resolveConfinedFile` checks `canonicalFile.path` against the base directory boundary.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | Filename `../../etc/passwd` enters `FormatUtils.sanitizeFileName` | Path prefix stripped to `passwd` |
| 2 | `StorageExporter.resolveConfinedFile` resolves canonical file inside app storage | Verifies canonical path starts with `baseCanonical.path + File.separator` |
| 3 | File can only be written inside the dedicated partial/download directory | **Handled Safely** |

### 3. XML External Entity Rejection in DASH Manifests
#### Summary
| Field | Value |
|---|---|
| Issue Type | Unsafe XML Entity Resolution |
| Impact | Medium |
| Affected File | `app/src/main/java/com/example/media/ManifestParser.kt:222` |
| Test Scenario | Malicious `.mpd` manifest containing `<!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>` |

#### How It Was Fixed
Configured `DocumentBuilderFactory` with `FEATURE_SECURE_PROCESSING`, `disallow-doctype-decl = true`, and disabled external general/parameter entities and external DTD loading.

#### Step-by-Step Trace
| Step | What Happens in the Code | Outcome |
|---|---|---|
| 1 | DASH XML payload reaches `ManifestParser.parseDashManifest` | Passed to hardened `DocumentBuilderFactory` |
| 2 | Parser encounters `<!DOCTYPE ...>` declaration at line 231 | Throws `SAXParseException` immediately before entity lookup |
| 3 | `runCatching` catches exception and returns empty variant list | **Handled Safely** |
