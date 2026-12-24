package com.nodedev.browser

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.regex.Pattern
import kotlin.concurrent.thread

/** Uses the app like a person would, against a small website running on the emulator itself. */
@RunWith(AndroidJUnit4::class)
class WalkThrough {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app: Context = ins.targetContext
    private val device = UiDevice.getInstance(ins)
    private val shots = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }
    private var n = 0
    private var frozen = false

    private fun shot(name: String) { device.takeScreenshot(File(shots, "%02d-%s.png".format(++n, name)), .5f, 90) }
    private fun find(s: BySelector, wait: Long = 12_000): UiObject2 {
        val o = device.wait(Until.findObject(s), wait)
        if (o == null) shot("MISSING")
        assertNotNull("not on screen: $s", o)
        return o
    }
    private fun tap(text: String) = find(By.text(text)).click()
    private fun tapIcon(label: String) = find(By.desc(label)).click()
    private fun pause(ms: Long) = Thread.sleep(ms)
    /** Runs on the app's main thread. If that thread is frozen, says exactly where. */
    private fun <R> ui(block: () -> R): R {
        var r: Result<R>? = null
        val done = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(app.mainLooper).post { r = runCatching(block); done.countDown() }
        if (!done.await(20, java.util.concurrent.TimeUnit.SECONDS)) {
            android.util.Log.e("NodeBrowser", "FROZEN-NOW")
            if (!frozen) { frozen = true; pause(70_000) }
            throw AssertionError("FROZEN at " + app.mainLooper.thread.stackTrace.take(16).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
        }
        return r!!.getOrThrow()
    }
    private fun until(what: String, ms: Long = 25_000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (ui(check)) return; pause(200) }
        shot("TIMEOUT"); throw AssertionError("timed out: $what; at ${ui { Browser.current?.url }}")
    }

    private val failed = ArrayList<String>()
    /** A failed step is noted and the walk goes on, so one run shows every problem. */
    private fun step(name: String, block: () -> Unit) {
        android.util.Log.i("NodeBrowser", "STEP $name")
        runCatching(block).onFailure { failed += "$name: ${it.message ?: it}" + (it.stackTrace.firstOrNull { f -> f.methodName.startsWith("useTheBrowser") }?.let { f -> " (line ${f.lineNumber})" } ?: "") }
        runCatching { ui { Browser.host?.screen = Screen.None; Browser.host?.finding = false } }.onFailure { failed += "after $name: ${it.message}" }
        pause(300)
    }

    private fun visit(address: String) {
        find(By.text(Pattern.compile("Search or type address|Search privately|localhost.*"))).click()
        val box = find(By.clazz("android.widget.EditText"))
        box.text = address
        pause(500)
        device.pressEnter()
    }

    private fun visitNow(url: String) { ui { Browser.load(url) }; until(url) { Browser.current!!.let { !it.loading && it.title.isNotBlank() && it.url == url } } }

    private val big = ByteArray(3_000_000) { (it * 31).toByte() }

    private fun serve(): Int {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val s = server.accept()
                thread(isDaemon = true) {
                    runCatching {
                        s.use {
                            val path = s.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrElse(1) { "/" }
                            val out = s.getOutputStream()
                            fun send(type: String, body: ByteArray, extra: String = "", length: Int = body.size) {
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: $length\r\n${extra}Connection: close\r\n\r\n".toByteArray()); out.write(body); out.flush()
                            }
                            val head = "<!doctype html><meta name=viewport content='width=device-width'><style>body{font:18px sans-serif;margin:24px}a,button,select{display:block;margin:22px 0;font-size:22px}</style>"
                            when {
                                path.startsWith("/file") -> send("application/octet-stream", big, "Content-Disposition: attachment; filename=\"node test.bin\"\r\n")
                                path.startsWith("/broken") -> send("application/octet-stream", ByteArray(5000), "Content-Disposition: attachment; filename=\"broken.bin\"\r\n", 900_000)
                                path.startsWith("/two") -> send("text/html", "$head<title>Second page</title><h1>Second page</h1>".toByteArray())
                                else -> send("text/html", """$head<title>Test site</title><h1>Test site</h1><a href=/two>Go to two</a><a href=/two target=_blank>Two in new tab</a><a href=/file>Get file</a><a href=/broken>Get broken file</a><button onclick="document.title='said '+confirm('Are you sure?')">Ask me</button><select onchange="document.title='picked '+value" aria-label=fruit><option>apple<option>mango</select>""".toByteArray())
                            }
                        }
                    }
                }
            }
        }
        return server.localPort
    }

    @Test fun useTheBrowser() {
        val port = serve()
        val site = "localhost:$port"
        device.executeShellCommand("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")

        // 1. The intro plays on a fresh open, then the start page appears by itself
        val open = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(open)
        find(By.text("Tap to skip"), 20_000)
        pause(700); shot("intro")
        assertTrue(ui { Browser.host!!.showIntro })
        until("intro ends") { !Browser.host!!.showIntro }
        pause(500); shot("start-page")

        step("2. Open a page, follow a link, go back") {
            visit(site)
            until("page title") { Browser.current?.title == "Test site" }
            pause(1500); shot("page"); pause(4000); shot("page-later")
            tap("Go to two")
            until("second page") { Browser.current?.title == "Second page" }
            device.pressBack()
            until("back") { Browser.current?.title == "Test site" }
        }

        step("3. Page questions") {
            tap("Ask me"); pause(600); shot("page-question")
            tap("OK")
            until("answer") { Browser.current?.title == "said true" }
            find(By.text("Ask me")).visibleBounds.let { b -> device.click(b.left + 60, b.bottom + 104) }; pause(600); shot("choices")
            tap("mango")
            until("choice") { Browser.current?.title == "picked mango" }
        }

        step("4. Downloads: one that works, one that breaks halfway, and leaving the tab while one runs") {
            tap("Get file")
            until("download done") { Downloads.items.firstOrNull()?.state == DownloadState.Done }
            val saved = ui { Downloads.items.first() }
            assertTrue(saved.name.startsWith("node test"))
            assertTrue(app.contentResolver.openInputStream(android.net.Uri.parse(saved.file))!!.use { it.readBytes() }.contentEquals(big))
            tap("Get broken file")
            until("broken download reported", 60_000) { Downloads.items.firstOrNull { it.name.startsWith("broken") }?.state == DownloadState.Failed }
        }

        step("5. A link in a new tab, then the tab screen") {
            tap("Two in new tab")
            until("new tab") { Browser.tabs.size == 2 && Browser.current?.title == "Second page" }
            pause(1200)
            tapIcon("Tabs, 2 open"); pause(1200); shot("tabs")
            tap("Done"); pause(400)
            device.pressBack()
            until("new tab closed by back") { Browser.tabs.size == 1 }
        }

        step("6. Menu and every screen") {
            tapIcon("Menu"); pause(600); shot("menu")
            tapIcon("Add bookmark")
            until("bookmark") { Browser.store.bookmarks.size == 1 }
            for (s in listOf("Bookmarks", "History", "Downloads", "Settings")) {
                tapIcon("Menu"); pause(400); tap(s); pause(900); shot(s.lowercase()); device.pressBack(); pause(400)
            }
            tapIcon("Menu"); pause(400); tap("Find in page")
            find(By.clazz("android.widget.EditText")).text = "file"
            device.waitForIdle(3000); runCatching { find(By.textContains("of 2"), 6000) }; shot("find")
            find(By.desc("Next match")).click(); pause(800); find(By.textContains("of 2"))
            tapIcon("Close find"); pause(500)
        }

        step("7. Typing shows suggestions") {
            find(By.text(Pattern.compile("localhost.*"))).click()
            find(By.clazz("android.widget.EditText")).text = "second"
            pause(900); shot("typing")
            device.pressBack(); pause(300)
            if (ui { Browser.host!!.screen } == Screen.Address) device.pressBack()
        }

        step("8. An address that does not exist shows a clear page") {
            visit("nothing-here.invalid/")
            pause(5000); shot("error-page")
        }

        step("9. Private tabs leave no history") {
            val before = Browser.store.history("").size
            ui { Browser.newTab(isPrivate = true) }; pause(700)
            visit("$site/two")
            until("private page") { Browser.current?.title == "Second page" }
            pause(500)
            assertEquals(before, Browser.store.history("").size)
            ui { Browser.closeAll(true) }
        }

        step("10. Themes") {
            for (t in nodeThemes) { ui { Prefs.chooseTheme(t.id); Browser.host!!.screen = Screen.Settings }; pause(400); if (t.id != "node") shot("theme-${t.id}") }
            ui { Prefs.chooseTheme("node"); Browser.host!!.screen = Screen.None }
        }

        step("11. Leaving and coming back does not replay the intro") {
            device.pressHome(); pause(1200)
            app.startActivity(open); pause(900)
            assertTrue("intro replayed on return", !ui { Browser.host!!.showIntro })
            shot("back-again")
        }

        step("12. Many tabs") {
            ui { repeat(12) { Browser.newTab("http://$site/two") } }
            until("many tabs") { Browser.tabs.size == 13 && Browser.current?.title == "Second page" }
            ui { Browser.host!!.screen = Screen.Tabs }; pause(1200); shot("many-tabs")
            ui { Browser.select(Browser.tabs.last()) }; pause(1500)
            assertTrue("background tabs sleep", ui { Browser.tabs.count { it.session != null } } <= 8)
            ui { Browser.select(Browser.tabs[1]) }
            until("sleeping tab wakes") { Browser.current!!.let { it.session != null && !it.loading && it.title == "Second page" } }
            ui { Browser.closeAll(false) }
            until("one start page left") { Browser.tabs.size == 1 && Browser.current!!.isHome }
        }

        step("13. A page that crashes does not take the app down") {
            visitNow("http://$site/two")
            ui { Browser.current!!.session!!.loadUri("about:crashcontent") }
            pause(6000); shot("after-crash")
            visitNow("http://$site/")
            until("works after crash") { Browser.current?.title == "Test site" }
        }

        step("14. Real websites") {
            for (site in listOf("wikipedia.org", "github.com", "nodedevfivem.github.io")) {
                ui { Browser.go(site) }
                until("$site opens", 45_000) { Browser.current!!.let { !it.loading && it.secure && it.title.isNotBlank() && site.substringBefore('.') in it.url } }
                pause(5000); shot(site)
            }
            ui { Browser.go("node browser android") }
            until("search", 45_000) { Browser.current!!.let { !it.loading && "google." in it.url } }
            pause(4000); shot("search")
        }

        assertTrue("Exception list: " + failed.joinToString(" || "), failed.isEmpty())
    }
}
