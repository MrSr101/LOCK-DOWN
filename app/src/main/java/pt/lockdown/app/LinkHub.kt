package pt.lockdown.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Guarda as apps ligadas, as atividades à espera e as já contadas (ficheiro "ligacoes").
 * Uma app nova fica "pendente" até a aceitares em Definições › Ligações; o que mandou entretanto
 * fica guardado e conta quando aceitas.
 */
object LinkHub {
    private const val FILE = "ligacoes"
    private const val CHANNEL = "ligacoes_v2"
    private const val NOTIF_NEW = 80
    private val lock = Any()

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun list(ctx: Context, key: String) = (sp(ctx).getString(key, "") ?: "").split(';').filter { it.isNotBlank() }
    private fun save(ctx: Context, key: String, items: List<String>) = sp(ctx).edit().putString(key, items.joinToString(";")).apply()

    fun apps(ctx: Context): List<LinkApp> = list(ctx, "apps").mapNotNull { LinkApp.decode(it) }
    private fun saveApps(ctx: Context, apps: List<LinkApp>) = save(ctx, "apps", apps.map { it.encode() })
    private fun putApp(ctx: Context, a: LinkApp) = saveApps(ctx, apps(ctx).filter { it.pkg != a.pkg } + a)
    fun app(ctx: Context, pkg: String) = apps(ctx).firstOrNull { it.pkg == pkg }

    private fun done(ctx: Context) = list(ctx, "feitas").mapNotNull { Links.decodeDone(it) }
    private fun saveDone(ctx: Context, d: List<LinkDone>) =
        save(ctx, "feitas", Links.prune(d, System.currentTimeMillis()).map { Links.encode(it) })

    fun waitingReports(ctx: Context, pkg: String? = null) =
        list(ctx, "espera").mapNotNull { Links.decodeReport(it) }.filter { pkg == null || it.pkg == pkg }
    private fun saveWaiting(ctx: Context, r: List<LinkReport>) = save(ctx, "espera", r.takeLast(30).map { Links.encode(it) })

    /** Pontos que as atividades à espera de [pkg] davam se aceitasses agora (aproximado). */
    fun waitingPoints(ctx: Context, pkg: String): Int {
        var d = done(ctx)
        var total = 0
        for (r in waitingReports(ctx, pkg)) {
            val c = Links.credit(r, d)
            if (c.points > 0) { total += c.points; d = d + LinkDone(r.key, r.type, r.start, r.end, c.minutes, c.points) }
        }
        return total
    }

    private fun label(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    // ---------- o que a outra app pede ----------

    fun state(ctx: Context, pkg: String): Bundle = synchronized(lock) {
        val a = app(ctx, pkg)
        Bundle().apply {
            putInt("versao", Links.PROTOCOL)
            putString("estado", a?.state ?: "nova")
            putBoolean("ligada", a?.on == true)
            putStringArrayList("tipos", ArrayList(Links.TYPES.map { "${it.id}:${it.pointsPerMin}" }))
            putInt("pontos", a?.points ?: 0)
        }
    }

    fun report(ctx: Context, pkg: String, b: Bundle): Bundle = synchronized(lock) {
        val now = System.currentTimeMillis()
        val start = b.getLong("inicio")
        val end = b.getLong("fim")
        val minutes = if (b.containsKey("minutos")) b.getInt("minutos") else ((end - start) / 60_000L).toInt()
        val km = if (b.containsKey("km")) b.getDouble("km") else null
        val r = LinkReport(pkg, b.getString("id") ?: "", b.getString("tipo") ?: "", start, end, minutes, km)
        Links.problem(r, now)?.let { return answer(Links.INVALID, 0, it) }

        var a = app(ctx, pkg) ?: LinkApp(pkg, label(ctx, pkg), LinkApp.WAITING, 0, 0L, emptySet()).also { notifyNew(ctx, it) }
        a = a.copy(types = a.types + r.type)
        putApp(ctx, a)
        when (a.state) {
            LinkApp.OFF -> return answer(Links.OFF, 0, "Ligação desligada no LOCK Down.")
            LinkApp.WAITING -> {
                val w = waitingReports(ctx)
                if (w.none { it.key == r.key }) saveWaiting(ctx, w + r)
                return answer(Links.PENDING, 0, "Aceita a ligação no LOCK Down (Definições › Ligações) para receberes os pontos.")
            }
        }
        val c = give(ctx, a, r)
        return answer(c.status, c.points, when (c.status) {
            Links.ACCEPTED -> if (c.points > 0) "+${c.points} pontos no LOCK Down." else "Registado, sem pontos: ${Prefs.FROZEN}."
            Links.LIMIT -> "Já chegaste ao máximo de hoje para isto."
            else -> "Esta atividade já tinha sido contada."
        })
    }

    /** Quanto dormiste na última noite. Só para apps que aceitaste; null = sem dados (ou app por aceitar). */
    fun sleep(ctx: Context, pkg: String): Bundle? {
        if (app(ctx, pkg)?.on != true) return null
        val n = try { kotlinx.coroutines.runBlocking { HealthSync.lastNight(ctx) } } catch (_: Exception) { null } ?: return null
        return Bundle().apply {
            putInt("versao", Links.PROTOCOL)
            putDouble("horas", n.minutes / 60.0)
            putLong("acordou", n.woke)
        }
    }

    private fun answer(status: String, points: Int, msg: String) = Bundle().apply {
        putInt("versao", Links.PROTOCOL)
        putString("estado", status)
        putInt("pontos", points)
        putString("mensagem", msg)
    }

    /** Conta uma atividade de uma app aceite: pontos, registo e aviso. */
    private fun give(ctx: Context, a: LinkApp, r: LinkReport, quiet: Boolean = false): Links.Credit {
        val d = done(ctx)
        val c = Links.credit(r, d).let { if (Prefs(ctx).run { pointsFrozen || onVacation(r.end) }) it.copy(points = 0) else it }
        if (c.status == Links.REPEATED && d.any { it.key == r.key }) return c
        saveDone(ctx, d + LinkDone(r.key, r.type, r.start, r.end, c.minutes, c.points))
        if (c.points > 0) {
            Prefs(ctx).addPoints(c.points)
            putApp(ctx, (app(ctx, a.pkg) ?: a).let { it.copy(points = it.points + c.points, last = maxOf(it.last, r.end)) })
            val t = Links.type(r.type)
            if (!quiet) Notify.points(ctx, "${t?.emoji ?: "🔗"} ${t?.name ?: r.type}: ${c.minutes} min (${a.name})",
                "+${c.points} pontos = +${c.points / 10} min de apps.")
        }
        return c
    }

    /**
     * Atividade de outro dispositivo teu, que chegou pelo relé (já decifrada com a chave: emparelhado = aceite).
     * Conta igual à chamada local "atividade", mas só viagens depois de emparelhar. Devolve (estado, pontos).
     */
    fun reportRemote(ctx: Context, device: String, r: LinkReport, pairedAt: Long): Pair<String, Int> = synchronized(lock) {
        val now = System.currentTimeMillis()
        if (Links.problem(r, now) != null || r.start < pairedAt - 60_000L) return Links.INVALID to 0
        val known = app(ctx, r.pkg)
        if (known?.state == LinkApp.OFF) return Links.OFF to 0
        val a = (known ?: LinkApp(r.pkg, device, LinkApp.ON, 0, 0L, emptySet())).let {
            it.copy(name = device, state = LinkApp.ON, types = it.types + r.type)
        }
        putApp(ctx, a)
        val c = give(ctx, a, r)
        c.status to c.points
    }

    /** Este dispositivo remoto está desligado em Definições › Ligações? */
    fun remoteOff(ctx: Context, pkg: String) = app(ctx, pkg)?.state == LinkApp.OFF

    /** "Desligar todos": esquece os dispositivos remotos (os pontos que deram ficam). */
    fun removeRemotes(ctx: Context) = synchronized(lock) {
        saveApps(ctx, apps(ctx).filter { !it.pkg.startsWith(RelayHub.PKG_PREFIX) })
    }

    // ---------- o que tu fazes em Definições › Ligações ----------

    /** Aceita a app e conta o que estava à espera. Devolve os pontos dados. */
    fun accept(ctx: Context, pkg: String): Int = synchronized(lock) {
        val a = (app(ctx, pkg) ?: return 0).copy(state = LinkApp.ON)
        putApp(ctx, a)
        val now = System.currentTimeMillis()
        val all = waitingReports(ctx)
        var pts = 0
        for (r in all.filter { it.pkg == pkg }) if (Links.problem(r, now) == null) pts += give(ctx, a, r, quiet = true).points
        saveWaiting(ctx, all.filter { it.pkg != pkg })
        if (pts > 0) Notify.points(ctx, "🔗 ${a.name} ligada", "+$pts pontos das atividades que estavam à espera.")
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_NEW)
        pts
    }

    fun setOn(ctx: Context, pkg: String, on: Boolean) = synchronized(lock) {
        app(ctx, pkg)?.let { putApp(ctx, it.copy(state = if (on) LinkApp.ON else LinkApp.OFF)) }
    }

    /** Esquece a app (e o que estava à espera). Se voltar a mandar, aparece outra vez para aceitares. */
    fun remove(ctx: Context, pkg: String) = synchronized(lock) {
        saveApps(ctx, apps(ctx).filter { it.pkg != pkg })
        saveWaiting(ctx, waitingReports(ctx).filter { it.pkg != pkg })
    }

    private fun notifyNew(ctx: Context, a: LinkApp) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Channels.make(nm, NotificationChannel(CHANNEL, "Ligações a outras apps", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 90,
            Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_DEFINICOES)
                .putExtra(MainActivity.EXTRA_SECTION, MainActivity.SETTINGS_LINKS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(NOTIF_NEW, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle(Lang.t("🔗 ${a.name} quer dar-te pontos"))
            .setContentText(Lang.t("Toca para aceitar a ligação."))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }
}

/**
 * Porta de entrada das outras apps: ContentResolver.call("content://pt.lockdown.app.ligacoes", método, null, extras).
 * Métodos: "estado", "atividade" e "sono" (ver docs/LIGACOES.md). Quem chama é identificado pelo Android (callingPackage),
 * por isso uma app não se pode fazer passar por outra.
 */
class LinkProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        val pkg = callingPackage ?: return null
        return when (method) {
            "estado" -> LinkHub.state(ctx, pkg)
            "atividade" -> LinkHub.report(ctx, pkg, extras ?: Bundle())
            "sono" -> LinkHub.sleep(ctx, pkg)
            else -> null
        }
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
