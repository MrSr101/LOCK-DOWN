package pt.lockdown.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.widget.Toast
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors

/**
 * Bloqueio de sites (pedido do David, 17 dez): uma VPN que fica só dentro do telemóvel e só vê as perguntas
 * de DNS. Com um navegador à frente, instagram.com, facebook.com e tiktok.com (das apps que tens bloqueadas)
 * "não existem". Nada sai do telemóvel por aqui além das perguntas de DNS normais, que seguem para o DNS da rede.
 */
class WebBlockVpn : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var reader: Thread? = null
    private val pool = Executors.newFixedThreadPool(4)
    @Volatile private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { shutdown(); stopSelf(); return START_NOT_STICKY }
        // Instalaste ou tiraste um navegador: refaz a VPN para o incluir.
        if (tun != null && WebBlock.browsers(this) != covered) shutdown()
        if (tun == null) establish()
        if (tun == null) stopSelf()
        return START_STICKY
    }

    private fun establish() {
        val b = Builder()
            .setSession("LOCK Down: sites")
            .addAddress(ADDRESS, 32)
            .addRoute(DNS_IP, 32)      // só as perguntas de DNS entram aqui
            .addDnsServer(DNS_IP)
            .setBlocking(true)
            .setMetered(false)         // segue a rede de baixo (Wi-Fi não fica "com limite")
        // O resto do tráfego (IPv4 e IPv6) segue direto pela rede, sem passar pela app.
        try { b.allowFamily(OsConstants.AF_INET); b.allowFamily(OsConstants.AF_INET6) } catch (_: Exception) {}
        // Só os navegadores passam pela VPN (David, 18 dez: a VPN atrapalhava o Android Auto). As outras apps
        // (Android Auto, mapas, Spotify…) nem a veem. Sem navegadores não há nada a fechar: não liga.
        val want = WebBlock.browsers(this)
        val allowed = want.filter { pkg -> try { b.addAllowedApplication(pkg); true } catch (_: Exception) { false } }.toSet()
        if (allowed.isEmpty()) return
        tun = try { b.establish() } catch (_: Exception) { null }
        if (tun != null) covered = want
        val fd = tun ?: return
        stopping = false
        running = true
        reader = Thread({ loop(fd) }, "dns-lockdown").apply { isDaemon = true; start() }
    }

    private fun loop(fd: ParcelFileDescriptor) {
        val input = FileInputStream(fd.fileDescriptor)
        val out = FileOutputStream(fd.fileDescriptor)
        val buf = ByteArray(32_767)
        while (!stopping) {
            val n = try { input.read(buf) } catch (_: Exception) { break }
            if (n <= 0) continue
            val udp = Packets.parse(buf, n) ?: continue
            if (udp.dstPort != 53) continue
            try { handle(udp, out) } catch (_: Exception) {}
        }
        if (tun == null || tun === fd) running = false // (uma VPN nova já pode estar ligada)
    }

    private fun handle(udp: Packets.Udp, out: FileOutputStream) {
        val name = Dns.name(udp.payload)
        val p = Prefs(this)
        val t = java.time.LocalTime.now()
        val holiday = p.vacationToday && !BlockRules.isBlockedTime(t.hour, t.minute)
        val domains = if (p.paused || holiday) emptySet() else WebRules.domainsFor(p.effectiveBlocked(System.currentTimeMillis()))
        val front = WebBlock.browserFront(this)
        if (name != null && WebRules.block(name, front, domains)) {
            write(out, Packets.build(udp.dst, udp.src, 53, udp.srcPort, Dns.nxdomain(udp.payload)))
            return
        }
        pool.execute {
            val resp = forward(udp.payload) ?: return@execute
            // Respostas dos sites vigiados ficam pouco tempo guardadas (para o navegador não as aproveitar).
            val r = if (name != null && WebRules.matches(name, domains)) Dns.capTtl(resp, 5) else resp
            try { write(out, Packets.build(udp.dst, udp.src, 53, udp.srcPort, r)) } catch (_: Exception) {}
        }
    }

    private fun write(out: FileOutputStream, packet: ByteArray) = synchronized(out) { out.write(packet) }

    /** Manda a pergunta ao DNS da rede (Wi-Fi ou dados) e devolve a resposta. */
    private fun forward(q: ByteArray): ByteArray? {
        for (server in upstream()) try {
            DatagramSocket().use { s ->
                protect(s)
                s.soTimeout = 4_000
                s.send(DatagramPacket(q, q.size, server, 53))
                val buf = ByteArray(4_096)
                val pkt = DatagramPacket(buf, buf.size)
                s.receive(pkt)
                return buf.copyOf(pkt.length)
            }
        } catch (_: Exception) {}
        return null
    }

    private fun upstream(): List<InetAddress> {
        val cm = getSystemService(ConnectivityManager::class.java)
        val nets = try {
            @Suppress("DEPRECATION")
            cm.allNetworks.filter { n ->
                val c = cm.getNetworkCapabilities(n)
                c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
        } catch (_: Exception) { emptyList() }
        val active = try { cm.activeNetwork } catch (_: Exception) { null }
        val ordered = nets.sortedByDescending { it == active }
        val servers = ordered.flatMap { cm.getLinkProperties(it)?.dnsServers.orEmpty() }
            .filter { it.hostAddress != DNS_IP }
            .sortedByDescending { it is Inet4Address }
        return (servers + FALLBACK.map { InetAddress.getByName(it) }).distinct().take(4)
    }

    /** Navegadores que esta VPN apanha. */
    private var covered: Set<String> = emptySet()

    private fun shutdown() {
        stopping = true
        running = false
        try { tun?.close() } catch (_: Exception) {}
        tun = null
    }

    override fun onRevoke() {
        // Desligaste a VPN nas definições (ou outra VPN tomou o lugar).
        shutdown()
        super.onRevoke()
    }

    override fun onDestroy() {
        shutdown()
        pool.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "pt.lockdown.app.PARAR_SITES"
        private const val ADDRESS = "10.111.222.1"
        const val DNS_IP = "10.111.222.2"
        private val FALLBACK = listOf("1.1.1.1", "8.8.8.8")

        @Volatile var running = false
    }
}

/** Ligar, desligar e vigiar o bloqueio de sites. */
object WebBlock {
    private var browsers: Set<String> = emptySet()
    private var browsersAt = 0L

    /** Navegadores instalados (vistos de 10 em 10 minutos). */
    fun browsers(ctx: Context): Set<String> {
        val now = System.currentTimeMillis()
        if (now - browsersAt > 10 * 60_000L || browsers.isEmpty()) {
            browsersAt = now
            browsers = try {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
                ctx.packageManager.queryIntentActivities(i, PackageManager.MATCH_ALL).map { it.activityInfo.packageName }.toSet()
            } catch (_: Exception) { emptySet() } + WebRules.BROWSERS - ctx.packageName
        }
        return browsers
    }

    fun browserFront(ctx: Context): Boolean = BlockService.currentForeground?.let { it in browsers(ctx) } == true

    /** Precisa de autorização (uma vez) para ligar a VPN. */
    fun needsConsent(ctx: Context) = try { VpnService.prepare(ctx) != null } catch (_: Exception) { true }

    fun start(ctx: Context) {
        if (needsConsent(ctx)) return
        try { ctx.startService(Intent(ctx, WebBlockVpn::class.java)) } catch (_: Exception) {}
    }

    fun stop(ctx: Context) {
        try { ctx.startService(Intent(ctx, WebBlockVpn::class.java).setAction(WebBlockVpn.ACTION_STOP)) } catch (_: Exception) {}
    }

    /** DNS privado com um nome escrito (ex.: dns.google): as perguntas não passam pela app e os sites não fecham. */
    fun privateDnsName(ctx: Context): String? = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.privateDnsServerName
    } catch (_: Exception) { null }

    /**
     * Outra VPN ligada (Tailscale, a do trabalho…)? O Android só deixa uma de cada vez: enquanto essa estiver ligada,
     * o LOCK Down sai da frente (não fecha o navegador nem a tenta desligar).
     */
    fun otherVpn(ctx: Context): Boolean = !WebBlockVpn.running && try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        (cm.allNetworks.toList() + listOfNotNull(cm.activeNetwork)).any {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    } catch (_: Exception) { false }

    /** Porque é que o bloqueio de sites não está a funcionar agora (ou null se está). */
    fun problem(ctx: Context): String? = when {
        otherVpn(ctx) -> "outra"
        !WebBlockVpn.running -> "vpn"
        privateDnsName(ctx) != null -> "dns"
        else -> null
    }
}

/** Pede a autorização da VPN (o Android mostra um aviso uma vez) e liga o bloqueio de sites. */
class WebBlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ask = try { VpnService.prepare(this) } catch (_: Exception) { null }
        if (ask == null) { done(true); return }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(ask, 1)
        } catch (_: Exception) { done(false) }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        done(resultCode == RESULT_OK)
    }

    private fun done(ok: Boolean) {
        if (ok) {
            Prefs(this).webBlock = true
            WebBlock.start(this)
            Lang.toast(this, "Pronto: no navegador, os sites das apps bloqueadas ficam fechados.", Toast.LENGTH_LONG).show()
        } else {
            Lang.toast(this, "Sem esta autorização, o bloqueio de sites não liga.", Toast.LENGTH_LONG).show()
        }
        BlockService.suppress(1_500L)
        finish()
    }
}
