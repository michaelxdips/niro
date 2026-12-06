package com.niro.chat.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.niro.chat.MainActivity

/**
 * One definition of "open a new chat" for the tile and the widget.
 *
 * Both surfaces are outside the activity, so they cannot call the view model. They hand the activity
 * an explicit extra, and `MainActivity` consumes it after the chat view model exists. The extra is a
 * boolean rather than a nullable string: "new chat" has no argument, and an empty extra cannot be
 * confused with a conversation id.
 */
object NiroWidgetIntents {

    const val ACTION_NEW_CHAT = "com.niro.chat.action.NEW_CHAT"
    const val EXTRA_NEW_CHAT = "com.niro.chat.extra.NEW_CHAT"

    fun newChat(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
        action = ACTION_NEW_CHAT
        putExtra(EXTRA_NEW_CHAT, true)
        // singleTop in the manifest plus these flags: an existing activity receives onNewIntent
        // instead of a second task, so the transcript is not duplicated.
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP
    }

    fun openApp(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
    }

    fun newChatPendingIntent(context: Context, requestCode: Int = 1): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            newChat(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun openAppPendingIntent(context: Context, requestCode: Int = 2): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            openApp(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
