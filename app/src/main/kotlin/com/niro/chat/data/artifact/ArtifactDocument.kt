package com.niro.chat.data.artifact

import java.io.File

/** Text of either kind of artifact: the body verbatim, or the bounded read of the file. */
fun readArtifactText(content: ArtifactContent, maxBytes: Int = 1 shl 20): ArtifactText? =
    when (content) {
        is ArtifactContent.Inline -> ArtifactText(body = content.body, truncated = false)
        is ArtifactContent.File -> readArtifactText(File(content.absolutePath), maxBytes)
    }

/**
 * A minimal HTML shell around an SVG body, ready for `WebView.loadDataWithBaseURL`.
 *
 * SVG is XML: loading the raw file as HTML makes the WebView show markup instead of the drawing, so it
 * is wrapped in a document that centres the image. The two colours arrive as CSS `#RRGGBB` strings
 * from the active `MaterialTheme.colorScheme`, which is why this function has no theme of its own, a
 * dark or AMOLED surface must not paint a light rectangle behind the drawing while it loads.
 */
fun svgDocument(svg: String, background: String, onSurface: String): String = """
    <!DOCTYPE html>
    <html><head>
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <style>html,body{margin:0;padding:0;background:$background;color:$onSurface}svg{max-width:100%;height:auto;display:block;margin:0 auto}</style>
    </head><body>$svg</body></html>
""".trimIndent()
