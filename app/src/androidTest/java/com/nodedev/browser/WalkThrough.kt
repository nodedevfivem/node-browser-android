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
        shot("TIMEOUT"); throw AssertionError("timed out: $what; at ${ui { Browser.current?.url }} titled ${ui { Browser.current?.title }}")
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

    /** Types the phone's PIN into Android's own question. */
    private fun pin() { pause(2500); device.executeShellCommand("input text 1234"); pause(400); device.executeShellCommand("input keyevent 66"); pause(1500) }

    /** Says no to Android's question. The first press may only close the keyboard. */
    private fun cancel() { repeat(4) { if (device.findObject(By.text("Unlock")) == null) { device.pressBack(); pause(1300) } } }

    private fun keyboardOpen() = ui { androidx.core.view.ViewCompat.getRootWindowInsets(Browser.host!!.window.decorView)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true }

    /** Taps the page's own boxes, as on a login page. The keyboard must open and the letters must arrive. */
    private fun logIn(site: String, where: String, fresh: Boolean = true) {
        if (fresh) visitNow("http://$site/login")
        pause(800)
        val had = ui { Browser.current!!.title }.substringAfter("typed ", "/0").substringBefore("/")
        val boxes = device.wait(Until.findObjects(By.clazz("android.widget.EditText")), 8000)
        assertTrue("$where: ${boxes?.size} boxes", boxes != null && boxes.size == 2)
        val (mail, pass) = boxes.map { it.visibleCenter }
        device.click(mail.x, mail.y); pause(1800)
        assertTrue("$where: no keyboard for the email box", keyboardOpen())
        device.executeShellCommand("input text ana"); until("$where: email arrives") { Browser.current!!.title.startsWith("typed ") && Browser.current!!.title.substringBefore("/").length == 6 + had.length + 3 }
        device.click(pass.x, pass.y); pause(1500)
        assertTrue("$where: no keyboard for the password box", keyboardOpen())
        val before = ui { Browser.current!!.title }.substringAfterLast("/").toInt()
        device.executeShellCommand("input text secret"); until("$where: password arrives") { Browser.current!!.title.endsWith("/${before + 6}") }
        shot("typing-" + where.replace(' ', '-'))
        device.pressBack(); pause(900)
        assertTrue("$where: keyboard did not close", !keyboardOpen())
    }

    /** The address bar must sit above the phone's own buttons. */
    private fun barClear(where: String) {
        val inset = ui { androidx.core.view.ViewCompat.getRootWindowInsets(Browser.host!!.window.decorView)!!.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom }
        val bottom = find(By.desc("Menu")).visibleBounds.bottom
        assertTrue("$where: bar ends at $bottom, buttons start at ${device.displayHeight - inset}", inset > 0 && bottom <= device.displayHeight - inset)
    }

    private fun visitNow(url: String) { ui { Browser.load(url) }; until(url) { Browser.current!!.let { !it.loading && it.title.isNotBlank() && it.url == url } } }

    private val big = ByteArray(3_000_000) { (it * 31).toByte() }

    private val cookies = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun serve(): Int {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) {
                val s = server.accept()
                thread(isDaemon = true) {
                    runCatching {
                        s.use {
                            val reader = s.getInputStream().bufferedReader()
                            val path = reader.readLine().orEmpty().split(' ').getOrElse(1) { "/" }
                            val cookie = generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }.toList().firstOrNull { it.startsWith("cookie:", true) } ?: "no cookie"
                            val out = s.getOutputStream()
                            fun send(type: String, body: ByteArray, extra: String = "", length: Int = body.size) {
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: $length\r\n${extra}Connection: close\r\n\r\n".toByteArray()); out.write(body); out.flush()
                            }
                            val head = "<!doctype html><meta name=viewport content='width=device-width'><style>body{font:18px sans-serif;margin:24px}a,button,select{display:block;margin:22px 0;font-size:22px}</style>"
                            when {
                                path.startsWith("/file") -> send("application/octet-stream", big, "Content-Disposition: attachment; filename=\"node test.bin\"\r\n")
                                path.startsWith("/broken") -> send("application/octet-stream", ByteArray(5000), "Content-Disposition: attachment; filename=\"broken.bin\"\r\n", 900_000)
                                path.startsWith("/clip") -> send("video/webm", ins.context.assets.open("clip.webm").use { it.readBytes() })
                                path.startsWith("/play") -> send("text/html", """$head<title>Player</title><h1>Player</h1><video id=v src=/clip.webm loop playsinline width=300></video><button onclick="v.play()">Play it</button><button onclick="v.requestFullscreen()">Go full</button><script>navigator.mediaSession.metadata=new MediaMetadata({title:'Test song',artist:'NODE'});navigator.mediaSession.setActionHandler('nexttrack',()=>{document.title='next pressed'});setInterval(()=>{if(!v.paused)document.title='at '+Math.floor(v.currentTime)},500)</script>""".toByteArray())
                                // Stops its own video when it hears that nobody is looking, as YouTube does
                                path.startsWith("/tube") -> send("text/html", """$head<title>Tube</title><h1>Tube</h1><video id=v src=/clip.webm loop playsinline width=300></video><button onclick="v.play()">Play it</button><script>let n=0,why='';const stop=w=>{if(document.hidden||document.visibilityState!='visible'){why=w;v.pause()}};document.addEventListener('visibilitychange',()=>stop('event'));document.onvisibilitychange=()=>stop('on');window.addEventListener('visibilitychange',()=>stop('window'),true);setInterval(()=>{stop('look');if(!v.paused)n++;document.title='tube '+n+' '+why;if(parent!=window)parent.postMessage(document.title,'*')},500)</script>""".toByteArray())
                                path.startsWith("/framed") -> send("text/html", """$head<title>Framed</title><h1>Framed</h1><script>onmessage=e=>document.title=e.data;const f=document.createElement('iframe');f.src='http://localtest.me:'+location.port+'/tube';f.width=340;f.height=420;f.allow='autoplay';document.body.append(f)</script>""".toByteArray())
                                path.startsWith("/ads") -> send("text/html", """$head<title>Ads page</title><h1>Ads page</h1><div class="sponsored-ads" id=box style="height:120px;background:gold">AD BOX</div><button onclick="let s=document.createElement('script');s.src='https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js?'+Math.random();s.onload=()=>document.title='ad loaded '+box.offsetHeight;s.onerror=()=>document.title='ad blocked '+box.offsetHeight;document.head.append(s)">Load an ad</button>""".toByteArray())
                                path.startsWith("/mine") -> { cookies += cookie; send("application/octet-stream", cookie.toByteArray(), "Content-Disposition: attachment; filename=\"mine.txt\"\r\n") }
                                path.startsWith("/who") -> send("text/html", """$head<title>x</title><h1>Who</h1><script>if(location.search)document.cookie='who='+location.search.slice(1)+';max-age=99999;path=/';document.title=document.cookie||'nobody'</script>""".toByteArray())
                                path.startsWith("/login") -> send("text/html", """$head<title>Login</title><h1>Login</h1><input id=u type=email placeholder="Email" style="font-size:22px;display:block;margin:20px 0"><input id=p type=password placeholder="Password" style="font-size:22px;display:block"><script>u.oninput=p.oninput=()=>document.title='typed '+u.value+'/'+p.value.length</script>""".toByteArray())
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

        step("2b. Typing on a login page") {
            logIn(site, "first time")
            visit("$site/login"); until("typed address") { Browser.current?.title == "Login" }; pause(500)
            logIn(site, "after the address bar", fresh = false)
            visitNow("http://$site/")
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

        step("15. NODE Shield blocks ads, and can be turned off for one site") {
            until("shield awake") { Shield.ready }
            visitNow("http://localtest.me:$port/ads"); pause(1500)
            tap("Load an ad")
            until("ad blocked and its box hidden") { Browser.current?.title == "ad blocked 0" }
            until("counted once") { Browser.current!!.blocked == 1 }
            find(By.desc("Not secure, site details")).click(); pause(900); shot("site-sheet")
            tap("NODE Shield on this site"); pause(500); device.pressBack()
            until("reloaded") { Browser.current?.title == "Ads page" && !Browser.current!!.loading }; pause(1500)
            tap("Load an ad")
            android.util.Log.i("NodeBrowser", "AD SERVER " + runCatching { (java.net.URL("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js?0.5").openConnection() as java.net.HttpURLConnection).responseCode }.toString())
            until("ad allowed") {  Browser.current?.title == "ad loaded 120" }
            ui { Shield.setFor(Browser.current!!, true) }; pause(500)
            until("reloaded again") { Browser.current?.title == "Ads page" && !Browser.current!!.loading }; pause(1500)
            tap("Load an ad")
            until("blocked again") { Browser.current?.title == "ad blocked 0" }
            val wrong = ArrayList<String>()
            repeat(3) { k ->
                for (on in listOf(false, true)) {
                    android.util.Log.i("NodeBrowser", "ROUND $k $on")
                    ui { Shield.setFor(Browser.current!!, on) }; pause(300)
                    until("reloaded $k") { Browser.current?.title == "Ads page" && !Browser.current!!.loading }; pause(1000)
                    tap("Load an ad"); val want = if (on) "ad blocked 0" else "ad loaded 120"
                    runCatching { until("round", 9000) { Browser.current?.title == want } }.onFailure { wrong += "$k $on ${ui { Browser.current?.title }}" }
                }
            }
            assertTrue("rounds: $wrong", wrong.isEmpty())
        }

        step("16. Background sound, media buttons") {
            visitNow("http://$site/play"); pause(1000)
            tap("Play it")
            until("playing") { MediaHub.playing && Browser.current!!.title.startsWith("at ") }
            until("notification service") { MediaService.running != null }
            pause(1200)
            device.pressHome(); pause(3000)
            val first = ui { Browser.current!!.title }
            pause(4000)
            assertTrue("sound stopped in the background: $first, ${ui { Browser.current!!.title }}", ui { Browser.current!!.title } != first && ui { MediaHub.playing })
            device.openNotification(); pause(1500); shot("media-notification"); device.pressBack(); pause(500)
            device.executeShellCommand("cmd media_session dispatch pause")
            until("media button pauses") { !MediaHub.playing }
            device.executeShellCommand("cmd media_session dispatch play")
            until("media button plays") { MediaHub.playing }
            device.executeShellCommand("cmd media_session dispatch next")
            until("next") { Browser.current!!.title == "next pressed" || MediaHub.canNext }
            app.startActivity(open); pause(1500)
        }

        fun ticks() = Browser.current!!.title.split(' ').getOrNull(1)?.toIntOrNull() ?: -1 // on the app's own thread
        fun count() = ui { ticks() }
        fun screenOff(seconds: Long) { device.sleep(); pause(seconds * 1000); device.wakeUp(); pause(700); device.executeShellCommand("wm dismiss-keyguard"); pause(1200) }
        step("16b. Websites that stop their own video keep playing") {
            for (where in listOf("tube", "framed")) {
                visitNow("http://$site/$where"); pause(1200); tap("Play it")
                until("$where plays") { MediaHub.playing && ticks() > 2 }
                device.pressHome(); pause(2000); val a = count(); pause(6000); val b = count()
                assertTrue("$where: stopped after Home ($a, $b, ${ui { Browser.current!!.title }})", b > a + 3 && ui { MediaHub.playing })
                app.startActivity(open); pause(1500)
                val c = count(); val off = if (where == "tube") 60L else 15L; screenOff(off); val d = count()
                android.util.Log.i("NodeBrowser", "SCREEN OFF $where $off s: $c to $d, ${ui { Browser.current!!.title }}")
                assertTrue("$where: stopped with the screen off ($c, $d, ${ui { Browser.current!!.title }})", d > c + off * 7 / 10 && ui { MediaHub.playing })
                app.startActivity(open); pause(1000)
                ui { MediaHub.pause() }; until("$where: pause still works") { !MediaHub.playing }
            }
            // Nothing playing: the page is told as usual
            visitNow("http://$site/tube"); device.pressHome(); pause(2500); app.startActivity(open); pause(1500)
            assertTrue("the page should have heard it: ${ui { Browser.current!!.title }}", ui { Browser.current!!.title }.split(' ').last().any { it.isLetter() })
            // With the setting off, leaving the app is silence
            ui { Prefs.useBackgroundPlay(false) }; tap("Play it"); until("plays") { MediaHub.playing }
            device.pressHome(); until("silent with the setting off") { !MediaHub.playing }
            ui { Prefs.useBackgroundPlay(true) }; app.startActivity(open); pause(1200); ui { Browser.goHome(Browser.current!!) }; pause(600); visitNow("http://$site/play"); pause(800)
        }

        step("17. Floating video") {
            if (!ui { MediaHub.playing }) tap("Play it")
            tap("Go full")
            until("fullscreen") { Browser.current!!.fullScreen }
            pause(1500); shot("fullscreen-early"); pause(5000); shot("fullscreen-video")
            assertTrue("shape known", ui { Browser.current!!.videoWidth } > 0)
            device.pressHome()
            until("floats") { Browser.host!!.floating }
            pause(2500); shot("floating"); assertTrue("still playing", ui { MediaHub.playing })
            app.startActivity(open)
            until("back to full size") { !Browser.host!!.floating }
            pause(1500); device.pressBack()
            until("left fullscreen") { !Browser.current!!.fullScreen }
            pause(2500); shot("after-fullscreen"); barClear("after fullscreen")
            ui { Browser.goHome(Browser.current!!) }
            until("sound ends with the page") { !MediaHub.playing && MediaService.running == null }
        }

        step("17b. Going home and straight to another page never brings the old one back") {
            repeat(4) { n ->
                visitNow("http://$site/")
                ui { Browser.goHome(Browser.current!!) }
                if (n % 2 == 1) pause(60L * n)
                ui { Browser.load("http://$site/two") }
                until("the new page, try $n", 10_000) { Browser.current!!.title == "Second page" }
            }
        }

        step("18. Extensions") {
            ui { Browser.host!!.screen = Screen.Extensions }; pause(900); shot("extensions")
            ui { Addons.install(Addons.picks[0]) }
            find(By.text("Add uBlock Origin?"), 90_000); pause(400); shot("extension-question")
            find(By.text("Cancel")).visibleBounds.centerY().let { y -> device.findObjects(By.text("Add")).first { kotlin.math.abs(it.visibleBounds.centerY() - y) < 20 }.click() }
            until("installed", 60_000) { Addons.list.any { it.id == Addons.picks[0].id && it.metaData.enabled } }
            until("NODE Shield steps aside") { !Shield.on }
            pause(1500); shot("extension-installed"); ui { Browser.host!!.screen = Screen.None }
            val t0 = System.currentTimeMillis()
            ui { Browser.load("http://$site/two") }
            until("first page after adding it", 90_000) { Browser.current!!.title == "Second page" }
            android.util.Log.i("NodeBrowser", "TIME first page after uBlock ${System.currentTimeMillis() - t0} ms")
            until("its button", 60_000) { Addons.button(Addons.list.first(), Browser.current) != null }
            tapIcon("Menu"); pause(900); shot("menu-extension")
            tap("uBlock Origin")
            until("popup") { Addons.popup != null }
            pause(5000); shot("extension-popup")
            device.pressBack()
            until("popup closed") { Addons.popup == null }
            ui { Addons.setOn(Addons.list.first(), false) }
            until("off, NODE Shield is back") { !Addons.list.first().metaData.enabled && Shield.on }
            ui { Addons.remove(Addons.list.first()) }
            until("removed") { Addons.list.isEmpty() }
            pause(500); barClear("after extensions")
        }

        step("19. Fresh filters and YouTube") {
            until("filters updated on the phone", 150_000) { Shield.updated }
            ui { Browser.go("https://m.youtube.com/watch?v=jNQXAC9IVRw") }
            pause(20_000); shot("youtube")
        }

        step("20. Profiles keep everything apart") {
            ui { Browser.closeAll(false); Browser.snack = null }
            ui { Browser.load("http://$site/who?main") }; until("cookie") { Browser.current!!.title == "who=main" }
            val marks = ui { Browser.store.bookmarks.size }
            ui { Browser.store.addBookmark("http://$site/two", "Mine") }
            tapIcon("Menu"); pause(700); shot("menu-tiles"); tap("Main"); pause(600)
            tap("Add a profile"); find(By.clazz("android.widget.EditText")).text = "Work"; pause(400); shot("new-profile"); tap("Create")
            until("in the new profile") { Profiles.current.name == "Work" && Browser.tabs.size == 1 && Browser.current!!.isHome }
            assertTrue("bookmarks leaked", ui { Browser.store.bookmarks.isEmpty() && Browser.store.notes.isEmpty() })
            ui { Browser.load("http://$site/who") }; until("no login from the other profile") { Browser.current!!.title == "nobody" }
            ui { Browser.load("http://$site/who?work") }; until("own login") { Browser.current!!.title == "who=work" }
            ui { Browser.download("http://$site/mine", false) }; until("download without the other login") { cookies.size == 1 && Downloads.active.isEmpty() }
            assertEquals("no cookie", cookies[0])
            ui { Prefs.addQuickLink(Page("https://example.com/", "OnlyWork")) }
            ui { Browser.host!!.screen = Screen.Profiles }; pause(800); shot("profiles")
            tap("Main")
            until("back, with its tab") { Profiles.current.isMain && Browser.current!!.title == "who=main" }
            assertEquals(marks + 1, ui { Browser.store.bookmarks.size })
            assertTrue("quick links leaked", ui { Prefs.quickLinks.none { it.title == "OnlyWork" } })
            ui { Browser.load("http://$site/who") }; until("still logged in") { Browser.current!!.title == "who=main" }
            val work = ui { Profiles.list.first { it.name == "Work" } }
            ui { assertTrue(Browser.switchProfile(work)) }; until("its tab too") { Browser.current!!.title == "who=work" }
            visitNow("http://$site/two") // the other page would set its cookie again by itself
            ui { Browser.clearSiteData(true, false) }; pause(2500)
            ui { Browser.load("http://$site/who") }; until("cookies cleared here") { Browser.current!!.title == "nobody" }
            ui { assertTrue(Browser.switchProfile(Profiles.list.first { it.isMain })) }
            ui { Browser.load("http://$site/who") }; until("but not there") { Browser.current!!.title == "who=main" }
            ui { Browser.deleteProfile(work) }; pause(800)
            assertTrue("files left behind", !app.getDatabasePath(work.database).exists() && Profiles.list.size == 1)
            ui { Browser.store.removeBookmark("http://$site/two") }
        }

        step("21. Notes") {
            tapIcon("Menu"); pause(500); tap("Notes"); pause(700); shot("notes-empty"); tap("New note")
            find(By.text("Write here")); device.findObjects(By.clazz("android.widget.EditText"))[1].text = "Buy milk and see www.example.com today."
            device.findObjects(By.clazz("android.widget.EditText"))[0].text = "Shopping"
            pause(1200); shot("note-editor")
            find(By.text("example.com")); ui { Notes.close() }; pause(500)
            find(By.text("Shopping"))
            // Really on the phone, not only on the screen
            val copy = Store(app, "node.db"); ui { copy.loadAll() }
            assertTrue("saved: ${copy.notes.toList()}", copy.notes.any { it.title == "Shopping" && it.body.startsWith("Buy milk") }); copy.close()
            ui { Notes.addPage("http://$site/two", "Second page", Browser.store.notes.first()); Notes.addPage("http://$site/", "Test site", null) }
            assertEquals(2, ui { Browser.store.notes.size })
            assertTrue(ui { Browser.store.notes.first { it.title == "Shopping" }.body.endsWith("Second page\nhttp://$site/two") })
            ui { Browser.store.saveNote(Browser.store.notes.first { it.title == "Shopping" }.copy(pinned = true)) }
            pause(700); shot("notes"); assertEquals("Shopping", ui { Browser.store.notes.first().title })
            tap("Test site"); pause(400); tapIcon("Delete note"); until("deleted") { Browser.store.notes.size == 1 }
            for (k in 1..12) {
                val begun = System.currentTimeMillis()
                val seen = device.findObject(By.text("Undo")) != null
                android.util.Log.i("NodeBrowser", "UNDO look $k: seen $seen, message ${ui { Browser.snack?.text }}, took ${System.currentTimeMillis() - begun} ms")
                if (k == 3) { shot("note-undo"); if (!seen) runCatching { device.dumpWindowHierarchy(File(shots, "undo-tree.xml")) } }
                if (seen && k >= 3) break
                pause(250)
            }
            tap("Undo"); until("back again") { Browser.store.notes.size == 2 }
            ui { Browser.host!!.screen = Screen.None }; visitNow("http://$site/two")
            tapIcon("Menu"); pause(500); tap("Save page to Notes"); pause(500); shot("save-to-note"); tap("New note")
            until("page saved") { Browser.store.notes.size == 3 }
        }

        step("22. Workspaces") {
            ui { Browser.closeAll(false) }; visitNow("http://$site/")
            ui { Browser.newTab("http://$site/two") }; until("two") { Browser.current!!.title == "Second page" }
            ui { Browser.newTab("http://$site/who") }; until("three") { Browser.current!!.title == "who=main" }
            tapIcon("Menu"); pause(500); tap("Workspaces"); pause(700); tap("Save tabs")
            find(By.clazz("android.widget.EditText")).text = "Morning"; pause(300); tap("Save")
            until("saved") { Browser.store.workspaces.size == 1 && Browser.store.workspaces[0].pages.size == 3 }
            tap("Morning"); pause(700); shot("workspaces"); ui { Browser.host!!.screen = Screen.None }; pause(400)
            ui { Browser.closeAll(false) }; visitNow("http://$site/play")
            ui { Browser.host!!.screen = Screen.Workspaces }; pause(600); tap("Open")
            until("all three, the right one in front") { Browser.tabs.size == 3 && Browser.current!!.title == "who=main" }
            assertEquals("only the front page loads", 1, ui { Browser.tabs.count { it.session != null } })
            tap("Undo")
            until("the old tab is back") { Browser.tabs.size == 1 && Browser.current!!.url.endsWith("/play") }
            ui { Browser.openWorkspace(Browser.store.workspaces[0], false) }; until("added") { Browser.tabs.size == 4 }
            ui { Browser.closeAll(false) }; pause(400); tap("Undo"); until("closing all can be undone") { Browser.tabs.size == 4 && Browser.current!!.title == "who=main" }
            ui { Browser.closeAll(false) }
        }

        step("23. Data from version 0.3 survives the update") {
            app.deleteDatabase("old-test.db")
            app.openOrCreateDatabase("old-test.db", 0, null).use { d ->
                d.execSQL("CREATE TABLE history(url TEXT PRIMARY KEY, title TEXT NOT NULL, visits INTEGER NOT NULL, time INTEGER NOT NULL)")
                d.execSQL("CREATE TABLE bookmarks(url TEXT PRIMARY KEY, title TEXT NOT NULL, time INTEGER NOT NULL)")
                d.execSQL("CREATE TABLE downloads(id INTEGER PRIMARY KEY, url TEXT NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, size INTEGER NOT NULL, state TEXT NOT NULL, file TEXT, time INTEGER NOT NULL)")
                d.execSQL("INSERT INTO bookmarks VALUES('https://a.com/','A',1)"); d.version = 1
            }
            val old = Store(app, "old-test.db"); ui { old.loadAll(); old.saveNote(Note(5, "t", "b", false, 1)) }; pause(500)
            assertEquals(1, old.bookmarks.size); old.close()
            val again = Store(app, "old-test.db"); ui { again.loadAll() }; assertEquals(1, again.notes.size); again.close(); app.deleteDatabase("old-test.db")
        }

        step("24. Lock") {
            // Without a phone lock there is nothing to check against, so it explains that
            ui { Browser.host!!.screen = Screen.Settings }; pause(600)
            repeat(4) { if (device.findObject(By.text("Lock Neorbit")) == null) { device.swipe(500, device.displayHeight * 3 / 4, 500, device.displayHeight / 3, 30); pause(700) } }
            tap("Lock Neorbit"); pause(600); assertTrue(!ui { Prefs.lockApp }); find(By.textStartsWith("First set a fingerprint")); shot("no-phone-lock")
            device.executeShellCommand("locksettings set-pin 1234"); pause(1500)
            tap("Lock Neorbit"); pause(1500); shot("pin-question"); pin()
            until("lock is on") { Prefs.lockApp }
            pause(400); shot("lock-settings")
            ui { Browser.host!!.screen = Screen.None }; visitNow("http://$site/two")
            device.pressHome(); pause(1500); app.startActivity(open)
            until("locked on return") { AppLock.locked }
            pause(1800); shot("locked")
            cancel() // stays locked, with a button
            assertTrue("cancel must not open it", ui { AppLock.locked })
            find(By.text("Neorbit is locked")); shot("locked-button")
            assertTrue("page readable behind the lock", device.findObject(By.text("Second page")) == null)
            tap("Unlock"); pin(); until("unlocked") { !AppLock.locked }
            assertEquals("Second page", ui { Browser.current!!.title })
            logIn(site, "after unlocking")
            // The same page, with a box already in use when the lock came
            device.pressHome(); pause(1200); app.startActivity(open); until("locked with a box in use") { AppLock.locked }; pause(1000); pin(); until("open again") { !AppLock.locked }
            logIn(site, "after a second lock", fresh = false)
            // Proof of the cause of the 0.5.0 fault: without this one switch the keyboard stays away
            ui { engineView!!.isFocusable = false; engineView!!.isFocusable = true }
            visitNow("http://$site/login"); pause(800)
            device.findObjects(By.clazz("android.widget.EditText")).first().visibleCenter.let { device.click(it.x, it.y) }; pause(1800)
            android.util.Log.i("NodeBrowser", "OLD FAULT put back: keyboard open ${keyboardOpen()}")
            ui { engineView!!.isFocusableInTouchMode = true }; device.pressBack(); pause(600); visitNow("http://$site/two")
            // A minute's grace
            ui { Prefs.useLockDelay(60) }; device.pressHome(); pause(1000); app.startActivity(open); pause(1200)
            assertTrue("locked too early", !ui { AppLock.locked }); ui { Prefs.useLockDelay(0) }
            // Private tabs only
            ui { Prefs.useLockApp(false); Prefs.useLockPrivate(true); Browser.newTab("http://$site/two", true) }; pause(1500)
            device.pressHome(); pause(1000); app.startActivity(open)
            until("private locked") { AppLock.privateLocked && !AppLock.locked }
            pause(1500); cancel(); shot("private-locked"); tap("Go to my normal tabs")
            until("normal tab") { !Browser.current!!.isPrivate && Browser.current!!.title == "Second page" }
            ui { Browser.closeAll(true) }; assertTrue(!ui { AppLock.privateLocked })
            // A locked profile
            val p = ui { Profiles.add("Secret", 2, true) }
            ui { Browser.host!!.screen = Screen.Profiles }; pause(600); tap("Secret"); pin()
            until("inside") { Profiles.current.id == p.id }
            device.pressHome(); pause(1000); app.startActivity(open); until("locks by itself") { AppLock.locked }; pin(); until("open") { !AppLock.locked }
            ui { Browser.switchProfile(Profiles.list.first { it.isMain }); Browser.deleteProfile(p); Prefs.useLockPrivate(false); Prefs.useLockApp(true) }
            pause(1500)
        }

        step("25. Passcode for a profile") {
            ui { Prefs.useLockApp(false); Browser.closeAll(false) }; visitNow("http://$site/two")
            fun type(code: String) { code.forEach { c -> tap(c.toString()); pause(60) }; tapIcon("Unlock") }
            ui { Browser.host!!.screen = Screen.Profiles }; pause(600)
            tap("Add a profile"); find(By.clazz("android.widget.EditText")).text = "Bank"; pause(300)
            tap("Lock with a passcode"); pause(500)
            val boxes = device.findObjects(By.clazz("android.widget.EditText")); assertEquals(3, boxes.size)
            boxes[1].text = "2468"; device.findObjects(By.clazz("android.widget.EditText"))[2].text = "2469"; pause(500)
            find(By.text("The two passcodes are different.")); tap("Create"); pause(600); assertEquals(1, ui { Profiles.list.size })
            device.findObjects(By.clazz("android.widget.EditText"))[2].text = "2468"; pause(500); shot("new-passcode"); tap("Create")
            until("in the new profile") { Profiles.current.name == "Bank" && Profiles.current.code != null }
            assertTrue("stored in the clear", "2468" !in app.getSharedPreferences("node", 0).getString("profiles", "")!!)
            ui { Browser.host!!.screen = Screen.Profiles }; pause(500); tap("Main"); until("back") { Profiles.current.isMain }
            // Wrong, then right
            ui { Browser.host!!.screen = Screen.Profiles }; pause(500); tap("Bank"); pause(700)
            type("1111"); find(By.text("Wrong passcode. Try again.")); shot("wrong-passcode"); assertTrue(ui { Profiles.current.isMain })
            type("2468"); until("opened by passcode") { Profiles.current.name == "Bank" && Browser.host!!.asking == null }
            // Leaving locks it, and only the passcode opens it
            device.pressHome(); pause(1000); app.startActivity(open); until("locked") { AppLock.locked }; pause(900)
            find(By.text("Bank is locked")); shot("passcode-lock")
            type("2468"); until("unlocked") { !AppLock.locked }
            // Five wrong tries mean waiting, also after the app was closed
            device.pressHome(); pause(1000); app.startActivity(open); until("locked again") { AppLock.locked }; pause(900)
            repeat(5) { k -> type("0000"); until("try ${k + 1} counted") { app.getSharedPreferences("node", 0).getInt("tries-${Profiles.current.id}", 0) == k + 1 }; pause(2500) }
            find(By.textStartsWith("Too many wrong tries")); shot("too-many-tries")
            assertTrue(ui { Profiles.waitFor(Profiles.current) } in 1..30)
            // Forgotten: the profile goes, the others stay
            tap("Forgot it?"); pause(600); shot("forgot"); tap("Delete Bank"); pin()
            until("gone, back in Main") { Profiles.list.size == 1 && Profiles.current.isMain && !AppLock.locked }
            assertEquals("Second page", ui { Browser.current!!.title })
        }

        step("26. Bookmarks file") {
            ui { AppLock.unlocked(); if (!Profiles.current.isMain) Browser.abandonProfile(Profiles.current) }
            val before = ui { Browser.store.bookmarks.toList() }
            ui { Browser.store.addBookmark("https://neorbit.test/a", "Rocket 🚀 & more") }
            ui { Browser.host!!.screen = Screen.Bookmarks }; pause(600); tap("Import/Export"); pause(600); shot("bookmark-file"); tap("Save as a file")
            find(By.text(Pattern.compile("save", Pattern.CASE_INSENSITIVE))).click()
            until("saved") { Browser.snack?.text?.endsWith("saved") == true }
            val all = ui { Browser.store.bookmarks.toList() }
            ui { all.forEach { Browser.store.removeBookmark(it.url) } }
            tap("Import/Export"); pause(600); tap("Open a bookmarks file"); pause(2500); shot("file-picker")
            find(By.textContains("Neorbit-Bookmarks")).click()
            find(By.text("Add")); shot("import-question"); tap("Add")
            until("all back") { Browser.store.bookmarks.size == all.size }
            assertEquals(all.map { it.url to it.title }, ui { Browser.store.bookmarks.map { it.url to it.title } })
            pause(500); val copy = Store(app, "node.db"); ui { copy.loadAll() }; assertEquals(all.size, copy.bookmarks.size); copy.close()
            ui { Browser.store.removeBookmark("https://neorbit.test/a") }; assertEquals(before.size, ui { Browser.store.bookmarks.size })
        }

        step("27. QR scanner") {
            device.executeShellCommand("pm grant ${app.packageName} android.permission.CAMERA"); ui { Browser.closeAll(false) }
            tapIcon("Menu"); pause(600); device.swipe(500, device.displayHeight * 3 / 4, 500, device.displayHeight / 2, 20); pause(400); shot("menu-scan"); tap("Scan a QR code")
            pause(6000); shot("scanner")
            android.util.Log.i("NodeBrowser", "CAMERA looked at ${QrReader.looked}, spread ${QrReader.spread}")
            assertTrue("no pictures from the camera", QrReader.looked > 5)
            assertTrue("camera did not start", device.findObject(By.text("The camera did not start")) == null)
            ui { Browser.host!!.scanned = "http://$site/two" }
            find(By.text("Open page")); shot("scan-found"); tap("Open page")
            until("page from the code") { Browser.current?.title == "Second page" && Browser.host!!.screen == Screen.None }
        }

        step("28. Proof: without the fix, that page stops itself") {
            val app28 = org.mozilla.geckoview.WebExtensionController.EnableSource.APP
            ui { Browser.runtime!!.webExtensionController.disable(Shield.ext!!, app28) }; pause(2000)
            visitNow("http://$site/tube"); pause(1000); tap("Play it"); until("plays") { MediaHub.playing && ticks() > 2 }
            val a = count(); screenOff(12); val b = count()
            android.util.Log.i("NodeBrowser", "WITHOUT THE FIX screen off 12 s: $a to $b, ${ui { Browser.current!!.title }}")
            ui { Browser.runtime!!.webExtensionController.enable(Shield.ext!!, app28) }; pause(2500)
            app.startActivity(open); pause(800); ui { Prefs.useLockApp(true) }
        }

        assertTrue("Exception list: " + failed.joinToString(" || "), failed.isEmpty())
    }
}
