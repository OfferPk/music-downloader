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

    fun scrub(text: String): String {
        var out = text
        out = Regex(
            """(?im)^.*\b(?:set-cookie|cookie)\s*[:=].*$""",
        ).replace(out, "[cookies removed]")
        // Equals forms (v3.91): --cookies=/path and
        // --cookies-from-browser=chrome leaked past
        // the space-only rule into the Details view.
        out = Regex(
            """(?i)--cookies(?:-from-browser)?(?:\s+|=)\S+""",
        ).replace(out, "--cookies [removed]")
        // Query-string secret params (v3.91): ?key=...
        // in a bare URL the link rules did not catch.
        out = Regex(
            """(?i)([?&](?:key|token|access_token|""" +
                """api[_-]?key|secret|password|auth)=)""" +
                """[^\s&#]+""",
        ).replace(out) { it.groupValues[1] + "[removed]" }
        out = Regex(
            """(?i)\b(?:SID|HSID|SSID|APISID|SAPISID|""" +
                """LOGIN_INFO|__Secure-[\w-]+|c_user|xs|""" +
                """sessionid|sessionid_ss|sid_tt|""" +
                """passport_csrf_token)\s*=\s*[^\s;]+""",
        ).replace(out) {
            "${it.value.substringBefore('=')}=[removed]"
        }
        // Quoted JSON / assignment secrets and Basic auth
        // (v3.90): a refresh_token in a JSON error body or
        // an Authorization: Basic header must not survive
        // just because it is quoted or not Bearer.
        out = Regex(
            """(?i)(["']?(?:refresh_token|access_token|""" +
                """client_secret|session|sessionid|api[_-]?key|""" +
                """password|secret)["']?\s*[:=]\s*)""" +
                """(?:"[^"]*"|'[^']*'|[^\s,;}&]+)""",
        ).replace(out) { it.groupValues[1] + "[removed]" }
        // Every Authorization scheme (v3.91): Digest
        // carries username/response pairs, not only
        // Basic/Bearer tokens.
        out = Regex(
            """(?im)^.*\bAuthorization\s*:.*$""",
        ).replace(out, "Authorization: [removed]")
        // A Netscape cookies.txt line: domain, flag, path,
        // secure, expiry, name, value (tab-separated).
        out = Regex(
            """(?m)^\.?[\w.-]+\t(?:TRUE|FALSE)\t\S*\t""" +
                """(?:TRUE|FALSE)\t\d+\t[^\t]+\t\S+$""",
        ).replace(out, "[cookies removed]")
        return out
    }
}
