package com.offerpk.musicdownloader.diagnostics

/**
 * Removes cookie material from error text (v3.31).
 *
 * Since v3.31 the user may import login cookies, so every
 * place raw yt-dlp text can surface — the Error "Details"
 * view, stored error history, the copyable diagnostics
 * report — scrubs through here first. yt-dlp should never
 * print cookie values, but a raw log must not become the
 * leak if it ever does: Cookie/Set-Cookie headers, known
 * session-cookie assignments, pasted Netscape cookies.txt
 * lines and the --cookies file path all go.
 *
 * Light-touch by design: unlike [DiagnosticsReport.sanitize]
 * this keeps the rest of the message readable for the
 * on-device Details view. Diagnostics applies its full
 * sanitize on top of this.
 */
object SecretScrub {

    private val COOKIE_HEADER = Regex(
        """(?im)^.*\b(?:set-cookie2?|cookie2?)\s*[:=].*$""",
    )
    private val COOKIES_ARG = Regex(
        """(?i)--(?:cookies(?:-from-browser)?|password|""" +
            """video-password|username|api[-_]?key|token|""" +
            """access[-_]?token)(?:\s+|=)\S+""",
    )
    private val QUERY_SECRET = Regex(
        """(?i)([?&#](?:key|token|access_token|""" +
            """api[_-]?key|secret|password|auth|sig|""" +
            """signature|pot|lsig|ip|expire|expires|""" +
            """x-amz-signature|x-goog-signature)=)""" +
            """[^\s&#]+""",
    )
    private val USERINFO = Regex(
        """(?i)(https?://)[^\s/@:]+:[^\s/@]+@""",
    )
    private val SESSION_ASSIGN = Regex(
        """(?i)\b(?:SID|HSID|SSID|APISID|SAPISID|""" +
            """LOGIN_INFO|__Secure-[\w-]+|c_user|xs|""" +
            """sessionid|sessionid_ss|sid_tt|""" +
            """passport_csrf_token)\s*=\s*[^\s;]+""",
    )
    private val QUOTED_SECRET = Regex(
        """(?i)(["']?(?:refresh_token|access_token|""" +
            """client_secret|session|sessionid|api[_-]?key|""" +
            """password|secret|token|auth|sig|signature|""" +
            """key)["']?\s*[:=]\s*)""" +
            """(?:"[^"]*"|'[^']*'|[^\s,;}&]+)""",
    )
    private val AUTH_HEADER = Regex(
        """(?im)^.*\bAuthorization\s*:.*$""",
    )
    // v3.96: API-key headers the app itself can emit
    // (x-goog-api-key) plus common auth headers, plain and
    // quoted-JSON shapes; values never surface in Details.
    private val HEADER_SECRET = Regex(
        """(?i)(["']?(?:x-api-key|x-goog-api-key|""" +
            """x-auth-token|x-access-token|private-token|""" +
            """x-amz-security-token|authorization|cookie2?|""" +
            """set-cookie2?)["']?\s*[:=]\s*)""" +
            """(?:"[^"]*"|'[^']*'|[^\s,;}&]+)""",
    )
    private val BASIC_AUTH = Regex(
        """(?i)\bBasic\s+[A-Za-z0-9+/=]{8,}""",
    )
    private val BEARER = Regex(
        """(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{8,}""",
    )
    private val TOKEN_SHAPES = Regex(
        """\b(?:AIza[\w-]{20,}|AQ\.[\w.-]{20,}|""" +
            """sk-[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|""" +
            """eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}""" +
            """\.[A-Za-z0-9_-]{5,})\b""",
    )
    private val NETSCAPE = Regex(
        """(?m)^(?:#HttpOnly_)?\.?[\w.-]+\t""" +
            """(?:TRUE|FALSE)\t\S*\t""" +
            """(?:TRUE|FALSE)\t\d+\t[^\t]+\t\S+$""",
    )

    // v4.03: Details view paths (UNC, SAF id, file://,
    // unix/windows, spaced media path) never surface.
    private val PATH_SHAPES = Regex(
        "(?i)\\\\[^\\s\"']+" +
            "|\\bfile://\\S+" +
            "|\\bprimary:[^\\s\"']+" +
            "|(?<!\\S)(?:[A-Za-z]:\\\\|/(?!/))[^\"\\n]*?" +
            "\\.(?:mp3|m4a|aac|ogg|opus|webm|mp4|mkv|" +
            "part|flac|wav|json|m3u)\\b" +
            "|[A-Za-z]:\\\\[^\\s\"']+" +
            "|(?<![:/\\w])(?:/[\\w.\\-]+){2,}",
    )

    fun scrub(text: String): String {
        var out = text
        out = COOKIE_HEADER.replace(out, "[cookies removed]")
        out = COOKIES_ARG.replace(out) {
            it.value.substringBefore('=')
                .substringBefore(' ') + " [removed]"
        }
        out = QUERY_SECRET.replace(out) {
            it.groupValues[1] + "[removed]"
        }
        out = USERINFO.replace(out) {
            it.groupValues[1] + "[removed]@"
        }
        out = SESSION_ASSIGN.replace(out) {
            "${it.value.substringBefore('=')}=[removed]"
        }
        out = QUOTED_SECRET.replace(out) {
            it.groupValues[1] + "[removed]"
        }
        out = HEADER_SECRET.replace(out) {
            it.groupValues[1] + "[removed]"
        }
        out = AUTH_HEADER.replace(out, "Authorization: [removed]")
        out = BASIC_AUTH.replace(out, "Basic [removed]")
        out = BEARER.replace(out, "Bearer [removed]")
        out = TOKEN_SHAPES.replace(out, "[removed]")
        out = NETSCAPE.replace(out, "[cookies removed]")
        out = PATH_SHAPES.replace(out, "[path removed]")
        return out
    }
}
