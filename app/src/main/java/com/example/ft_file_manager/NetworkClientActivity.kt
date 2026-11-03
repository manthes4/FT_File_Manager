package com.example.ft_file_manager

import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.ChannelSftp

class NetworkClientActivity : AppCompatActivity() {

    private val scanResults = mutableListOf<String>()
    private lateinit var scanAdapter: ScanAdapter // Ο νέος μας adapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_network_client)

        // Αρχικοποίηση RecyclerView
        val rvScanResults = findViewById<RecyclerView>(R.id.rvScanResults)
        rvScanResults.layoutManager = LinearLayoutManager(this)
        scanAdapter = ScanAdapter(scanResults) { selectedIp ->
            // Όταν κάνεις κλικ σε μια IP από τη λίστα, να μπαίνει στο πεδίο Host
            findViewById<EditText>(R.id.etHost).setText(selectedIp)
        }
        rvScanResults.adapter = scanAdapter

        val btnScan = findViewById<Button>(R.id.btnScan)
        val progressBar = findViewById<ProgressBar>(R.id.scanProgress)

        val prefs = getSharedPreferences("network_prefs", Context.MODE_PRIVATE)
        val isLastSmb = prefs.getBoolean("is_smb", true)

        // Συνάρτηση για να γεμίζει τα πεδία ανάλογα με το τι επιλέγει ο χρήστης
        fun updateFields(isSmb: Boolean) {
            val prefix = if (isSmb) "smb" else "sftp"
            findViewById<EditText>(R.id.etHost).setText(prefs.getString("${prefix}_last_host", ""))
            findViewById<EditText>(R.id.etUser).setText(prefs.getString("${prefix}_last_user", ""))
            findViewById<EditText>(R.id.etPass).setText(prefs.getString("${prefix}_last_pass", ""))
            findViewById<EditText>(R.id.etPort).setText(prefs.getString("${prefix}_last_port", if (isSmb) "445" else "22"))
        }

// Αρχική φόρτωση
        if (isLastSmb) {
            findViewById<RadioButton>(R.id.rbSmb).isChecked = true
        } else {
            findViewById<RadioButton>(R.id.rbSftp).isChecked = true
        }
        updateFields(isLastSmb)

        btnScan.setOnClickListener {
            startNetworkScan(progressBar)
        }

        // 1. Πρώτα ορίζουμε τις μεταβλητές που χρειαζόμαστε
        val etPort = findViewById<EditText>(R.id.etPort)
        val btnConnect = findViewById<Button>(R.id.btnConnect)

// 2. Ο ΕΝΙΑΙΟΣ Listener για το SMB
        findViewById<RadioButton>(R.id.rbSmb).setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                // UI Αλλαγές
                btnConnect.text = "Σύνδεση (SMB)"
                etPort.setText("445")

                // Φόρτωση δεδομένων (Καλεί τη συνάρτηση που φτιάξαμε)
                updateFields(true)
            }
        }

// 3. Ο ΕΝΙΑΙΟΣ Listener για το SFTP
        findViewById<RadioButton>(R.id.rbSftp).setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                // UI Αλλαγές
                btnConnect.text = "Σύνδεση (SFTP)"
                etPort.setText("22")

                // Φόρτωση δεδομένων
                updateFields(false)
            }
        }

        findViewById<Button>(R.id.btnConnect).setOnClickListener {
            val host = findViewById<EditText>(R.id.etHost).text.toString()
            val user = findViewById<EditText>(R.id.etUser).text.toString()
            val pass = findViewById<EditText>(R.id.etPass).text.toString()
            val portString = findViewById<EditText>(R.id.etPort).text.toString()

            val isSmb = findViewById<RadioButton>(R.id.rbSmb).isChecked

            if (host.isNotEmpty()) {
                // Αν το πεδίο port είναι άδειο, παίρνει 445 για SMB ή 22 για SFTP
                val port =
                    if (portString.isNotEmpty()) portString.toInt() else (if (isSmb) 445 else 22)

                if (isSmb) {
                    connectToSMB(host, user, pass, port) // Προστέθηκε το port
                } else {
                    connectToSFTP(host, user, pass, port) // Προστέθηκε το port
                }
            } else {
                Toast.makeText(this, "Παρακαλώ εισάγετε IP", Toast.LENGTH_SHORT).show()
            }
        }

// --- ΕΛΕΓΧΟΣ ΓΙΑ ΣΥΝΔΕΣΗ ΑΠΟ DASHBOARD Ή ΑΓΑΠΗΜΕΝΑ ---
        val targetPath = intent.getStringExtra("TARGET_SMB_PATH") ?: ""
        val favoriteData = intent.getStringExtra("FAVORITE_SMB_DATA")

        if (!favoriteData.isNullOrEmpty()) {
            showLoading() // Εμφάνισε το λευκό κάλυμμα αμέσως
            loadFavoriteIntoFields(favoriteData)
        }
        else if (targetPath.isNotEmpty()) {
            showLoading() // Εμφάνισε το λευκό κάλυμμα
            // 2. BACKUP: Αν για κάποιο λόγο δεν υπάρχει το παραπάνω, έλεγξε το targetPath
            val isSftp = targetPath.startsWith("sftp://")
            val prefix = if (isSftp) "sftp://" else "smb://"

            var host = targetPath.removePrefix(prefix)
            if (host.contains("@")) host = host.substringAfter("@")

            var userExtra = intent.getStringExtra("SMB_USER") ?: ""
            var passExtra = intent.getStringExtra("SMB_PASS") ?: ""

            // Αναζήτηση αν λείπουν
            if (userExtra.isEmpty()) {
                val netPrefs = getSharedPreferences("network_settings", MODE_PRIVATE)
                userExtra = netPrefs.getString("user_$prefix$host", "") ?: ""
                passExtra = netPrefs.getString("pass_$prefix$host", "") ?: ""
            }

            findViewById<EditText>(R.id.etHost).setText(host)
            findViewById<EditText>(R.id.etUser).setText(userExtra)
            findViewById<EditText>(R.id.etPass).setText(passExtra)

            if (isSftp) {
                connectToSFTP(host, userExtra, passExtra, 22)
                findViewById<RadioButton>(R.id.rbSftp).isChecked = true
                findViewById<EditText>(R.id.etPort).setText("22")
                if (userExtra.isNotEmpty()) connectToSFTP(host, userExtra, passExtra, 22)
            } else {
                connectToSMB(host, userExtra, passExtra, 445)
                findViewById<RadioButton>(R.id.rbSmb).isChecked = true
                findViewById<EditText>(R.id.etPort).setText("445")
                if (userExtra.isNotEmpty()) connectToSMB(host, userExtra, passExtra, 445)
            }
        }
    }

    private fun showLoading() {
        findViewById<View>(R.id.loadingOverlay).visibility = View.VISIBLE
    }

    private fun hideLoading() {
        findViewById<View>(R.id.loadingOverlay).visibility = View.GONE
    }

    private fun startNetworkScan(progressBar: ProgressBar) {
        progressBar.visibility = View.VISIBLE
        scanResults.clear()
        scanAdapter.notifyDataSetChanged()

        lifecycleScope.launch(Dispatchers.IO) {
            val prefix = getNetworkPrefix()
            // Σάρωση δικτύου
            for (i in 1..254) {
                val testIp = "$prefix.$i"
                if (isIpReachable(testIp)) {
                    withContext(Dispatchers.Main) {
                        scanResults.add(testIp)
                        scanAdapter.notifyDataSetChanged() // <-- ΔΙΟΡΘΩΣΗ ΕΔΩ
                    }
                }
            }
            withContext(Dispatchers.Main) {
                progressBar.visibility = View.GONE
                // Μετά το Ping Scan, ξεκινάμε και το NSD (Bonjour) για CoreELEC
                discoverServices()
            }
        }
    }

    private fun getNetworkPrefix(): String {
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    // Ψάχνουμε για IPv4 διεύθυνση που δεν είναι localhost
                    if (!address.isLoopbackAddress && address is java.net.Inet4Address) {
                        val ip = address.hostAddress ?: continue
                        // Αν η IP είναι της μορφής 192.168.x.x ή 10.x.x.x κλπ.
                        val parts = ip.split(".")
                        if (parts.size == 4) {
                            // Παίρνουμε τα 3 πρώτα κομμάτια (π.χ. "192.168.10")
                            val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
                            Log.d("NETWORK_SCAN", "Εντοπίστηκε τοπική IP: $ip, Υποδίκτυο σάρωσης: $prefix")
                            return prefix
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        // Fallback σε περίπτωση που αποτύχει
        return "192.168.1"
    }

    private fun isIpReachable(ip: String): Boolean {
        return try {
            val address = InetAddress.getByName(ip)
            address.isReachable(300) // 300ms timeout
        } catch (e: Exception) {
            false
        }
    }

    private fun testSMBConnection(host: String, user: String, pass: String) {
        // Η υλοποίηση του SMBj θα μπει εδώ
        Toast.makeText(this, "Προσπάθεια σύνδεσης στο $host", Toast.LENGTH_SHORT).show()
    }

    private fun discoverServices() {
        val nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceType.contains("_smb") || service.serviceName.contains("CoreELEC")) {
                    nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                            val host = resolvedInfo.host.hostAddress
                            runOnUiThread {
                                val entry = "${resolvedInfo.serviceName} ($host)"
                                if (!scanResults.contains(entry)) {
                                    scanResults.add(entry)
                                    scanAdapter.notifyDataSetChanged()
                                }
                            }
                        }
                        override fun onResolveFailed(p0: NsdServiceInfo?, p1: Int) {}
                    })
                }
            }
            override fun onDiscoveryStarted(p0: String?) {}
            override fun onDiscoveryStopped(p0: String?) {}
            override fun onServiceLost(p0: NsdServiceInfo?) {}
            override fun onStartDiscoveryFailed(p0: String?, p1: Int) {}
            override fun onStopDiscoveryFailed(p0: String?, p1: Int) {}
        }
        nsdManager.discoverServices("_smb._tcp", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
    }

    private fun connectToSFTP(host: String, user: String, pass: String, port: Int) {
        // ΚΑΘΑΡΙΣΜΟΣ HOST: Αν είναι της μορφής "Name (192.168.10.51)", κρατάμε μόνο την IP
        var cleanHost = host.trim()
        if (cleanHost.contains("(") && cleanHost.contains(")")) {
            cleanHost = cleanHost.substringAfter("(").substringBefore(")").trim()
        }

        Log.d("SFTP_DEBUG", "=== START connectToSFTP ===")
        Log.d("SFTP_DEBUG", "Host (Cleaned): $cleanHost, Port: $port, User: $user")

        // Αποθήκευση τελευταίας σύνδεσης
        val prefs = getSharedPreferences("network_prefs", Context.MODE_PRIVATE)
        prefs.edit().apply {
            putString("sftp_last_host", cleanHost)
            putString("sftp_last_user", user)
            putString("sftp_last_pass", pass)
            putString("sftp_last_port", port.toString())
            putBoolean("is_smb", false)
            apply()
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                Log.d("SFTP_DEBUG", "Step 1: Συλλογή όλων των διαθέσιμων τοπικών IP (Router & Repeater subnets)")
                val localAddresses = mutableListOf<java.net.InetAddress>()
                try {
                    val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
                    while (interfaces.hasMoreElements()) {
                        val networkInterface = interfaces.nextElement()
                        val addresses = networkInterface.inetAddresses
                        while (addresses.hasMoreElements()) {
                            val addr = addresses.nextElement()
                            if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                                val hostAddr = addr.hostAddress ?: ""
                                if (hostAddr.startsWith("192.168.") || hostAddr.startsWith("10.") || hostAddr.startsWith("172.")) {
                                    localAddresses.add(addr)
                                    Log.d("SFTP_DEBUG", "Εντοπίστηκε τοπική IP: $hostAddr")
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("SFTP_DEBUG", "Σφάλμα ανεύρεσης τοπικών IP: ${e.message}")
                }

                val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager

                // Συνάρτηση έξυπνης σύνδεσης με αυτόματη αντιστοίχιση Subnet
                fun connectSocketWithRouting(socket: java.net.Socket, targetHost: String?, targetPort: Int) {
                    if (targetHost == null) {
                        socket.connect(java.net.InetSocketAddress(targetPort), 10000)
                        return
                    }

                    val targetPrefix = targetHost.substringBeforeLast(".")
                    val matchingLocal = localAddresses.find { it.hostAddress?.startsWith(targetPrefix) == true } ?: localAddresses.firstOrNull()

                    if (matchingLocal != null) {
                        try {
                            socket.bind(java.net.InetSocketAddress(matchingLocal, 0))
                            Log.d("SFTP_DEBUG", "Socket δεσμεύτηκε στην IP: ${matchingLocal.hostAddress} για στόχο $targetHost")
                        } catch (e: Exception) {
                            Log.e("SFTP_DEBUG", "Αποτυχία bindSocket στην IP ${matchingLocal.hostAddress}: ${e.message}")
                        }
                    }

                    // Δέσμευση απευθείας στο Android Network object (API 23+) αν ταιριάζει
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                        try {
                            val networks = connectivityManager.allNetworks
                            for (network in networks) {
                                val lp = connectivityManager.getLinkProperties(network)
                                val hasMatchingIp = lp?.linkAddresses?.any { it.address.hostAddress == matchingLocal?.hostAddress } == true
                                if (hasMatchingIp) {
                                    network.bindSocket(socket)
                                    Log.d("SFTP_DEBUG", "Socket bindSocket επιτυχές στο αντίστοιχo Network object!")
                                    break
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("SFTP_DEBUG", "Σφάλμα bindSocket σε Network object: ${e.message}")
                        }
                    }

                    socket.connect(java.net.InetSocketAddress(targetHost, targetPort), 10000)
                }

                // Custom SocketFactory για το JSch (SFTP)
                val sftpSocketFactory = object : com.jcraft.jsch.SocketFactory {
                    override fun createSocket(host: String, port: Int): java.net.Socket {
                        val socket = java.net.Socket()
                        connectSocketWithRouting(socket, host, port)
                        return socket
                    }

                    override fun getInputStream(socket: java.net.Socket): java.io.InputStream {
                        return socket.getInputStream()
                    }

                    override fun getOutputStream(socket: java.net.Socket): java.io.OutputStream {
                        return socket.getOutputStream()
                    }
                }

                val jsch = com.jcraft.jsch.JSch()
                Log.d("SFTP_DEBUG", "Step 2: Δημιουργία Session με JSch και ανάθεση SocketFactory")
                val session = jsch.getSession(user, cleanHost, port)
                session.setPassword(pass)
                session.setSocketFactory(sftpSocketFactory) // Εφαρμογή του custom factory

                val config = java.util.Properties()
                config["StrictHostKeyChecking"] = "no"
                session.setConfig(config)

                Log.d("SFTP_DEBUG", "Step 3: Κλήση session.connect()")
                session.connect(10000)
                Log.d("SFTP_DEBUG", "Step 3 SUCCESS: Η SFTP σύνδεση εγκαταστάθηκε.")
                session.disconnect()

                withContext(Dispatchers.Main) {
                    val intent = Intent(this@NetworkClientActivity, NetworkFileActivity::class.java).apply {
                        putExtra("PROTOCOL", "SFTP")
                        putExtra("HOST", cleanHost)
                        putExtra("USER", user)
                        putExtra("PASS", pass)
                        putExtra("PORT", port)
                        putExtra("START_PATH", ".")
                    }
                    startActivity(intent)
                    finish()
                }
            } catch (e: Exception) {
                val fullTrace = Log.getStackTraceString(e)
                Log.e("SFTP_DEBUG", "=== SFTP EXCEPTION CAUGHT ===")
                Log.e("SFTP_DEBUG", fullTrace)

                withContext(Dispatchers.Main) {
                    hideLoading()
                    val errorMsg = e.localizedMessage ?: e.javaClass.simpleName
                    Toast.makeText(this@NetworkClientActivity, "SFTP Error: $errorMsg", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun connectToSMB(host: String, user: String, pass: String, port: Int) {
        // ΚΑΘΑΡΙΣΜΟΣ HOST: Αν είναι της μορφής "Name (192.168.10.51)", κρατάμε μόνο την IP μέσα στις παρενθέσεις
        var cleanHost = host.trim()
        if (cleanHost.contains("(") && cleanHost.contains(")")) {
            cleanHost = cleanHost.substringAfter("(").substringBefore(")").trim()
        }

        Log.d("SMB_DEBUG", "=== START connectToSMB ===")
        Log.d("SMB_DEBUG", "Host (Cleaned): $cleanHost, Port: $port, User: $user")

        // --- ΑΠΟΘΗΚΕΥΣΗ ΤΕΛΕΥΤΑΙΑΣ ΣΥΝΔΕΣΗΣ ΓΙΑ ΤΟ UI ---
        val prefs = getSharedPreferences("network_prefs", Context.MODE_PRIVATE)
        prefs.edit().apply {
            putString("smb_last_host", cleanHost) // Αποθηκεύουμε την καθαρή IP
            putString("smb_last_user", user)
            putString("smb_last_pass", pass)
            putString("smb_last_port", port.toString())
            putBoolean("is_smb", true)
            apply()
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                Log.d("SMB_DEBUG", "Step 1: Σλλογή όλων των διαθέσιμων τοπικών IP (Router & Repeater subnets)")
                val localAddresses = mutableListOf<java.net.InetAddress>()
                try {
                    val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
                    while (interfaces.hasMoreElements()) {
                        val networkInterface = interfaces.nextElement()
                        val addresses = networkInterface.inetAddresses
                        while (addresses.hasMoreElements()) {
                            val addr = addresses.nextElement()
                            if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                                val hostAddr = addr.hostAddress ?: ""
                                if (hostAddr.startsWith("192.168.") || hostAddr.startsWith("10.") || hostAddr.startsWith("172.")) {
                                    localAddresses.add(addr)
                                    Log.d("SMB_DEBUG", "Εντοπίστηκε τοπική IP: $hostAddr")
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("SMB_DEBUG", "Σφάλμα ανεύρεσης τοπικών IP: ${e.message}")
                }

                val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager

                // Συνάρτηση έξυπνης σύνδεσης με αυτόματη αντιστοίχιση Subnet (192.168.1.x ή 192.168.10.x)
                fun connectSocketWithRouting(socket: java.net.Socket, targetHost: String?, targetPort: Int) {
                    if (targetHost == null) {
                        socket.connect(java.net.InetSocketAddress(targetPort), 5000)
                        return
                    }

                    // Εξάγουμε το subnet prefix του στόχου (π.χ. "192.168.1" ή "192.168.10")
                    val targetPrefix = targetHost.substringBeforeLast(".")
                    val matchingLocal = localAddresses.find { it.hostAddress?.startsWith(targetPrefix) == true } ?: localAddresses.firstOrNull()

                    if (matchingLocal != null) {
                        try {
                            socket.bind(java.net.InetSocketAddress(matchingLocal, 0))
                            Log.d("SMB_DEBUG", "Socket δεσμεύτηκε στην IP: ${matchingLocal.hostAddress} για στόχο $targetHost")
                        } catch (e: Exception) {
                            Log.e("SMB_DEBUG", "Αποτυχία bindSocket στην IP ${matchingLocal.hostAddress}: ${e.message}")
                        }
                    }

                    // Δέσμευση απευθείας στο Android Network object (API 23+) αν ταιριάζει
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                        try {
                            val networks = connectivityManager.allNetworks
                            for (network in networks) {
                                val lp = connectivityManager.getLinkProperties(network)
                                val hasMatchingIp = lp?.linkAddresses?.any { it.address.hostAddress == matchingLocal?.hostAddress } == true
                                if (hasMatchingIp) {
                                    network.bindSocket(socket)
                                    Log.d("SMB_DEBUG", "Socket bindSocket επιτυχές στο αντίστοιχo Network object!")
                                    break
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("SMB_DEBUG", "Σφάλμα bindSocket σε Network object: ${e.message}")
                        }
                    }

                    socket.connect(java.net.InetSocketAddress(targetHost, targetPort), 5000)
                }

                val customSocketFactory = object : javax.net.SocketFactory() {
                    override fun createSocket(): java.net.Socket {
                        return java.net.Socket()
                    }

                    override fun createSocket(host: String?, port: Int): java.net.Socket {
                        val socket = java.net.Socket()
                        connectSocketWithRouting(socket, host, port)
                        return socket
                    }

                    override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): java.net.Socket {
                        val socket = java.net.Socket()
                        if (localHost != null) socket.bind(java.net.InetSocketAddress(localHost, localPort))
                        socket.connect(java.net.InetSocketAddress(host, port), 5000)
                        return socket
                    }

                    override fun createSocket(address: java.net.InetAddress?, port: Int): java.net.Socket {
                        val socket = java.net.Socket()
                        connectSocketWithRouting(socket, address?.hostAddress, port)
                        return socket
                    }

                    override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int): java.net.Socket {
                        val socket = java.net.Socket()
                        if (localAddress != null) socket.bind(java.net.InetSocketAddress(localAddress, localPort))
                        socket.connect(java.net.InetSocketAddress(address, port), 5000)
                        return socket
                    }
                }

                Log.d("SMB_DEBUG", "Step 2: Δημιουργία SmbConfig με το δυναμικό SocketFactory")
                val smbConfig = com.hierynomus.smbj.SmbConfig.builder()
                    .withSocketFactory(customSocketFactory)
                    .withTimeout(5000, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .withSoTimeout(5000, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .build()

                val client = SMBClient(smbConfig)

                Log.d("SMB_DEBUG", "Step 3: Κλήση client.connect($cleanHost, $port)")
                client.connect(cleanHost, port).use { connection ->
                    Log.d("SMB_DEBUG", "Step 3 SUCCESS: Η SMB σύνδεση εγκαταστάθηκε.")

                    val auth = if (user.isEmpty() && pass.isEmpty()) {
                        Log.d("SMB_DEBUG", "Step 4: Χρήση Guest Authentication.")
                        AuthenticationContext.guest()
                    } else {
                        Log.d("SMB_DEBUG", "Step 4: Χρήση User Authentication για τον χρήστη: $user")
                        AuthenticationContext(user, pass.toCharArray(), "")
                    }

                    Log.d("SMB_DEBUG", "Step 5: Γίνεται authentication session...")
                    val session = connection.authenticate(auth)
                    Log.d("SMB_DEBUG", "Step 5 SUCCESS: Το session πιστοποιήθηκε.")

                    val commonShares = listOf("Storage", "Videos", "Music", "Update", "shared", "Public", "media", "data", "share")
                    var connectedShare: DiskShare? = null
                    var foundName = ""

                    Log.d("SMB_DEBUG", "Step 6: Έναρξη αναζήτησης κοινών shares...")
                    for (name in commonShares) {
                        try {
                            Log.d("SMB_DEBUG", "Δοκιμή share: $name")
                            val share = session.connectShare(name) as DiskShare
                            connectedShare = share
                            foundName = name
                            Log.d("SMB_DEBUG", "SUCCESS: Συνδέθηκε επιτυχώς στο share: $foundName")
                            break
                        } catch (shareEx: Exception) {
                            Log.d("SMB_DEBUG", "Αποτυχία share $name: ${shareEx.message}")
                            continue
                        }
                    }

                    if (connectedShare != null) {
                        Log.d("SMB_DEBUG", "Step 7: Άνοιγμα NetworkFileActivity με share: $foundName")
                        val netPrefs = getSharedPreferences("network_settings", MODE_PRIVATE)
                        netPrefs.edit().apply {
                            putString("user_smb://$cleanHost", user)
                            putString("pass_smb://$cleanHost", pass)
                            putString("user_$cleanHost", user)
                            putString("pass_$cleanHost", pass)
                            apply()
                        }

                        withContext(Dispatchers.Main) {
                            val intent = Intent(this@NetworkClientActivity, NetworkFileActivity::class.java).apply {
                                putExtra("HOST", cleanHost)
                                putExtra("USER", user)
                                putExtra("PASS", pass)
                                putExtra("SHARE", foundName)
                                putExtra("PORT", port)
                            }
                            startActivity(intent)
                            finish()
                        }
                    } else {
                        Log.e("SMB_DEBUG", "Step 7 FAILED: Δεν βρέθηκε κανένα συμβατό Share.")
                        withContext(Dispatchers.Main) {
                            hideLoading()
                            Toast.makeText(
                                this@NetworkClientActivity,
                                "Σφάλμα: Η σύνδεση έγινε αλλά δεν βρέθηκε συμβατό Share.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                val fullTrace = Log.getStackTraceString(e)
                Log.e("SMB_DEBUG", "=== SMB EXCEPTION CAUGHT ===")
                Log.e("SMB_DEBUG", fullTrace)

                withContext(Dispatchers.Main) {
                    hideLoading()
                    val errorMsg = e.localizedMessage ?: e.javaClass.simpleName
                    Toast.makeText(this@NetworkClientActivity, "Σφάλμα SMB: $errorMsg", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun loadFavoriteIntoFields(fav: String) {
        try {
            val isSftpFavorite = fav.startsWith("SFTP:")
            val fullUri = fav.substringAfter("*").trim()

            var host = ""
            var user = ""
            var pass = ""
            var port = if (isSftpFavorite) 22 else 445

            // 1. Ενημέρωση του RadioButton ΠΡΩΤΑ
            // Αυτό είναι κρίσιμο για να ξέρει η Activity σε τι mode βρίσκεται
            if (isSftpFavorite) {
                findViewById<RadioButton>(R.id.rbSftp).isChecked = true
            } else {
                findViewById<RadioButton>(R.id.rbSmb).isChecked = true
            }

            if (fullUri.contains("@")) {
                // ΠΕΡΙΠΤΩΣΗ Α: user:pass@host
                val cleanUri = if (isSftpFavorite) fullUri.removePrefix("sftp://") else fullUri.removePrefix("smb://")
                val userPass = cleanUri.substringBefore("@")
                val hostPort = cleanUri.substringAfter("@").substringBefore("/") // Κόβουμε τυχόν φακέλους μετά το host

                user = userPass.substringBefore(":")
                pass = userPass.substringAfter(":")

                if (hostPort.contains(":")) {
                    host = hostPort.substringBefore(":")
                    port = hostPort.substringAfter(":").toIntOrNull() ?: port
                } else {
                    host = hostPort
                }
            } else {
                // ΠΕΡΙΠΤΩΣΗ Β: Απλό URI (Από Dashboard)
                // Καθαρίζουμε το host ώστε να μην περιέχει τα folders (π.χ. 192.168.1.5/Videos -> 192.168.1.5)
                val tempHost = if (isSftpFavorite) fullUri.removePrefix("sftp://") else fullUri.removePrefix("smb://")
                host = tempHost.substringBefore("/")

                val netPrefs = getSharedPreferences("network_settings", MODE_PRIVATE)
                val prefix = if (isSftpFavorite) "sftp" else "smb"

                // Δοκιμάζουμε να βρούμε τα credentials
                user = netPrefs.getString("user_${prefix}://$host", "") ?: ""
                pass = netPrefs.getString("pass_${prefix}://$host", "") ?: ""

                if (user.isEmpty()) {
                    user = netPrefs.getString("user_$host", "") ?: ""
                    pass = netPrefs.getString("pass_$host", "") ?: ""
                }
            }

            // 2. Ενημέρωση UI πεδίων
            findViewById<EditText>(R.id.etHost).setText(host)
            findViewById<EditText>(R.id.etUser).setText(user)
            findViewById<EditText>(R.id.etPass).setText(pass)
            findViewById<EditText>(R.id.etPort).setText(port.toString())

            // 3. ΑΥΤΟΜΑΤΗ ΣΥΝΔΕΣΗ (με ένα μικρό delay για να "προλάβει" το UI)
            if (host.isNotEmpty() && user.isNotEmpty()) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (isSftpFavorite) {
                        connectToSFTP(host, user, pass, port)
                    } else {
                        connectToSMB(host, user, pass, port)
                    }
                }, 500) // 500ms είναι αρκετά για να φανεί η αλλαγή
            } else {
                Toast.makeText(this, "Παρακαλώ συμπληρώστε τα στοιχεία σύνδεσης", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.e("FAV_ERROR", "Error parsing favorite", e)
        }
    }

    inner class ScanAdapter(
        private val items: List<String>,
        private val onClick: (String) -> Unit
    ) : RecyclerView.Adapter<ScanAdapter.ViewHolder>() {

        inner class ViewHolder(v: View) : RecyclerView.ViewHolder(v) {
            val text: TextView = v.findViewById(android.R.id.text1)
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val v = android.view.LayoutInflater.from(parent.context)
                .inflate(android.R.layout.simple_list_item_1, parent, false)
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            holder.text.text = item
            holder.text.setTextColor(android.graphics.Color.WHITE)
            holder.itemView.setOnClickListener { onClick(item) }
        }

        override fun getItemCount() = items.size
    }
}