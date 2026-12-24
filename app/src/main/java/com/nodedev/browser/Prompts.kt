package com.nodedev.browser

import android.Manifest
import android.net.Uri
import android.webkit.MimeTypeMap
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse

class ChoiceItem(val id: String, val label: String, val selected: Boolean, val enabled: Boolean, val header: Boolean, val indent: Boolean)

/** Something a page is asking. Shown one at a time, and only while its tab is in front. */
sealed class PagePrompt(val tab: Tab) {
    abstract val onCancel: () -> Unit

    class Message(tab: Tab, val title: String, val text: String, val ok: String, val cancel: String?, val onOk: () -> Unit, override val onCancel: () -> Unit) : PagePrompt(tab)
    class Text(tab: Tab, val title: String, val text: String, val initial: String, val onOk: (String) -> Unit, override val onCancel: () -> Unit) : PagePrompt(tab)
    class Login(tab: Tab, val text: String, val onlyPassword: Boolean, val user: String, val onOk: (String, String) -> Unit, override val onCancel: () -> Unit) : PagePrompt(tab)
    class Choices(tab: Tab, val title: String, val items: List<ChoiceItem>, val multiple: Boolean, val onOk: (List<String>) -> Unit, override val onCancel: () -> Unit) : PagePrompt(tab)
    class Colour(tab: Tab, val initial: String, val onOk: (String) -> Unit, override val onCancel: () -> Unit) : PagePrompt(tab)
    class Date(tab: Tab, val type: Int, val initial: String, val onOk: (String) -> Unit, override val onCancel: () -> Unit) : PagePrompt(tab)
}

class PagePrompts(private val tab: Tab) : PromptDelegate {
    private val site get() = Address.host(tab.url)

    private fun show(p: PagePrompt) { Browser.prompts += p }

    override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt): GeckoResult<PromptResponse>? {
        val r = GeckoResult<PromptResponse>()
        show(PagePrompt.Message(tab, prompt.title?.ifBlank { null } ?: site, prompt.message.orEmpty(), "OK", null, { r.complete(prompt.dismiss()) }, { r.complete(prompt.dismiss()) }))
        return r
    }

    override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt): GeckoResult<PromptResponse>? {
        val r = GeckoResult<PromptResponse>()
        show(PagePrompt.Message(
            tab, prompt.title?.ifBlank { null } ?: site, prompt.message.orEmpty(), "OK", "Cancel",
            { r.complete(prompt.confirm(PromptDelegate.ButtonPrompt.Type.POSITIVE)) },
            { r.complete(prompt.confirm(PromptDelegate.ButtonPrompt.Type.NEGATIVE)) },
        ))
        return r
    }

    override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt): GeckoResult<PromptResponse>? {
        val r = GeckoResult<PromptResponse>()
        show(PagePrompt.Text(tab, prompt.title?.ifBlank { null } ?: site, prompt.message.orEmpty(), prompt.defaultValue.orEmpty(), { r.complete(prompt.confirm(it)) }, { r.complete(prompt.dismiss()) }))
        return r
    }

    override fun onAuthPrompt(session: GeckoSession, prompt: PromptDelegate.AuthPrompt): GeckoResult<PromptResponse>? {
        val r = GeckoResult<PromptResponse>()
        val only = prompt.authOptions.flags and PromptDelegate.AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD != 0
        show(PagePrompt.Login(
            tab, prompt.message?.ifBlank { null } ?: "$site asks you to sign in.", only, prompt.authOptions.username.orEmpty(),
            { u, p -> r.complete(if (only) prompt.confirm(p) else prompt.confirm(u, p)) }, { r.complete(prompt.dismiss()) },
        ))
        return r
    }

    override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt): GeckoResult<PromptResponse>? {
        val r = GeckoResult<PromptResponse>()
        val items = ArrayList<ChoiceItem>()
        for (c in prompt.choices) {
            if (c.separator) continue
            val group = c.items
            items += ChoiceItem(c.id, c.label, c.selected, !c.disabled, group != null, false)
            group?.forEach { items += ChoiceItem(it.id, it.label, it.selected, !it.disabled && !c.disabled, false, true) }
        }
        val multiple = prompt.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE
        show(PagePrompt.Choices(tab, prompt.title.orEmpty(), items, multiple, { ids -> r.complete(if (multiple) prompt.confirm(ids.toTypedArray()) else prompt.confirm(ids.first())) }, { r.complete(prompt.dismiss()) }))
        return r
    }

    override fun onColorPrompt(session: GeckoSession, prompt: PromptDelegate.ColorPrompt): GeckoResult<PromptResponse>? {
        val r = GeckoResult<PromptResponse>()
        show(PagePrompt.Colour(tab, prompt.defaultValue ?: "#000000", { r.complete(prompt.confirm(it)) }, { r.complete(prompt.dismiss()) }))
        return r
    }

    override fun onDateTimePrompt(session: GeckoSession, prompt: PromptDelegate.DateTimePrompt): GeckoResult<PromptResponse>? {
        val r = GeckoResult<PromptResponse>()
        show(PagePrompt.Date(tab, prompt.type, prompt.defaultValue.orEmpty(), { r.complete(prompt.confirm(it)) }, { r.complete(prompt.dismiss()) }))
        return r
    }

    override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt): GeckoResult<PromptResponse>? {
        val activity = Browser.host ?: return GeckoResult.fromValue(prompt.dismiss())
        val r = GeckoResult<PromptResponse>()
        val types = prompt.mimeTypes.orEmpty().mapNotNull { t ->
            when {
                '/' in t -> t
                t.startsWith(".") -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(t.drop(1).lowercase())
                else -> null
            }
        }.distinct().toTypedArray()
        val multiple = prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE
        activity.pickFiles(if (types.isEmpty()) arrayOf("*/*") else types, multiple) { uris: List<Uri> ->
            r.complete(
                when {
                    uris.isEmpty() -> prompt.dismiss()
                    multiple -> prompt.confirm(activity, uris.toTypedArray())
                    else -> prompt.confirm(activity, uris.first())
                },
            )
        }
        return r
    }

    override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptResponse>? {
        val target = prompt.targetUri
        Browser.snack = if (Address.isWeb(target)) Snack("Pop-up blocked", "Open") { Browser.newTab(target!!, tab.isPrivate, parent = tab) } else Snack("Pop-up blocked")
        return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY))
    }

    override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: PromptDelegate.BeforeUnloadPrompt): GeckoResult<PromptResponse>? {
        val r = GeckoResult<PromptResponse>()
        show(PagePrompt.Message(tab, "Leave this page?", "Changes you made may not be saved.", "Leave", "Stay", { r.complete(prompt.confirm(AllowOrDeny.ALLOW)) }, { r.complete(prompt.confirm(AllowOrDeny.DENY)) }))
        return r
    }

    override fun onRepostConfirmPrompt(session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt): GeckoResult<PromptResponse>? {
        val r = GeckoResult<PromptResponse>()
        show(PagePrompt.Message(tab, "Send the form again?", "Reloading repeats what you sent, such as an order or a comment.", "Send again", "Cancel", { r.complete(prompt.confirm(AllowOrDeny.ALLOW)) }, { r.complete(prompt.confirm(AllowOrDeny.DENY)) }))
        return r
    }

    override fun onSharePrompt(session: GeckoSession, prompt: PromptDelegate.SharePrompt): GeckoResult<PromptResponse>? {
        val text = listOfNotNull(prompt.text, prompt.uri).filter { it.isNotBlank() }.joinToString("\n")
        val activity = Browser.host
        if (activity == null || text.isEmpty()) return GeckoResult.fromValue(prompt.confirm(PromptDelegate.SharePrompt.Result.FAILURE))
        activity.share(text)
        return GeckoResult.fromValue(prompt.confirm(PromptDelegate.SharePrompt.Result.SUCCESS))
    }
}

class PagePermissions(private val tab: Tab) : PermissionDelegate {
    override fun onAndroidPermissionsRequest(session: GeckoSession, permissions: Array<out String>?, callback: PermissionDelegate.Callback) {
        val activity = Browser.host
        if (activity == null || permissions.isNullOrEmpty()) { callback.reject(); return }
        activity.askAndroid(permissions.toList().toTypedArray()) { granted ->
            // For location, the approximate answer is enough.
            val ok = granted.isNotEmpty() && (permissions.all { it in granted } || Manifest.permission.ACCESS_COARSE_LOCATION in granted)
            if (ok) callback.grant() else callback.reject()
        }
    }

    override fun onContentPermissionRequest(session: GeckoSession, perm: PermissionDelegate.ContentPermission): GeckoResult<Int>? {
        val question = when (perm.permission) {
            PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE, PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS ->
                return GeckoResult.fromValue(PermissionDelegate.ContentPermission.VALUE_ALLOW)
            PermissionDelegate.PERMISSION_GEOLOCATION -> "know your location"
            PermissionDelegate.PERMISSION_STORAGE_ACCESS -> "use its cookies inside another site"
            PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS, PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS -> "reach devices on your home network"
            else -> return GeckoResult.fromValue(PermissionDelegate.ContentPermission.VALUE_DENY)
        }
        val r = GeckoResult<Int>()
        Browser.prompts += PagePrompt.Message(
            tab, "Allow this site?", "${Address.host(perm.uri)} wants to $question.", "Allow", "Block",
            { r.complete(PermissionDelegate.ContentPermission.VALUE_ALLOW) }, { r.complete(PermissionDelegate.ContentPermission.VALUE_DENY) },
        )
        return r
    }

    override fun onMediaPermissionRequest(
        session: GeckoSession, uri: String,
        video: Array<out PermissionDelegate.MediaSource>?, audio: Array<out PermissionDelegate.MediaSource>?,
        callback: PermissionDelegate.MediaCallback,
    ) {
        val camera = video?.firstOrNull { it.source == PermissionDelegate.MediaSource.SOURCE_CAMERA }
        val mic = audio?.firstOrNull { it.source == PermissionDelegate.MediaSource.SOURCE_MICROPHONE }
        if (camera == null && mic == null) { callback.reject(); return }
        val what = listOfNotNull("camera".takeIf { camera != null }, "microphone".takeIf { mic != null }).joinToString(" and ")
        Browser.prompts += PagePrompt.Message(
            tab, "Allow this site?", "${Address.host(uri)} wants to use your $what.", "Allow", "Block",
            {
                val needed = listOfNotNull(Manifest.permission.CAMERA.takeIf { camera != null }, Manifest.permission.RECORD_AUDIO.takeIf { mic != null })
                val activity = Browser.host
                if (activity == null) callback.reject()
                else activity.askAndroid(needed.toTypedArray()) { ok -> if (ok.containsAll(needed)) callback.grant(camera, mic) else callback.reject() }
            },
            { callback.reject() },
        )
    }
}
