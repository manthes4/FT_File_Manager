package com.example.ft_file_manager

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.ft_file_manager.databinding.ActivityFtpBinding
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import java.io.File
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FtpActivity : AppCompatActivity() {
    private lateinit var binding: ActivityFtpBinding
    private val ftpClient = FTPClient()
    private var currentFtpPath = "/"
    private var ftpServer: org.apache.ftpserver.FtpServer? = null

    private var currentFtpFiles: List<FileModel> = listOf()

    private val ftpPathStack = java.util.Stack<String>()
    private lateinit var fileAdapter: FileAdapter
    private var isMultiSelectMode = false

    private val filePickerLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            uploadFileToFtp(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFtpBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prefs = getSharedPreferences("ftp_prefs", MODE_PRIVATE)

        val lastHost = prefs.getString("last_host", "")
        val targetHost = intent.getStringExtra("TARGET_HOST")

        // Προσδιορισμός ενεργού host/port για ανάγνωση των σωστών credentials
        val activeHostInput = targetHost ?: lastHost ?: ""
        val cleanActiveHost = activeHostInput.trim()
        val hostOnly = cleanActiveHost.substringBefore(":")
        val portOnly = if (cleanActiveHost.contains(":")) {
            cleanActiveHost.substringAfter(":").toIntOrNull() ?: 21
        } else {
            21
        }
        val fullHostKey = "$hostOnly:$portOnly"

        // Ανάγνωση credentials αποκλειστικά για τη συγκεκριμένη διεύθυνση
        val savedUser = prefs.getString("user_$fullHostKey", prefs.getString("last_user", ""))
        val savedPass = prefs.getString("pass_$fullHostKey", prefs.getString("last_pass", ""))

        if (targetHost != null) {
            binding.etHost.setText(targetHost)
        } else {
            binding.etHost.setText(lastHost)
        }

        binding.etUser.setText(savedUser)
        binding.etPass.setText(savedPass)

        binding.ftpRecyclerView.layoutManager = LinearLayoutManager(this)

        // Κουμπί Σύνδεσης Client
        binding.btnConnect.setOnClickListener {
            val hostInput = binding.etHost.text.toString().trim()
            val user = binding.etUser.text.toString()
            val pass = binding.etPass.text.toString()

            // Καθαρισμός παρένθεσης αν υπάρχει από τη σάρωση
            var cleanHost = hostInput
            if (cleanHost.contains("(") && cleanHost.contains(")")) {
                cleanHost = cleanHost.substringAfter("(").substringBefore(")").trim()
            }

            // Διαχωρισμός IP και Port (π.χ. 192.168.10.22:8080)
            val host = cleanHost.substringBefore(":")
            val port = if (cleanHost.contains(":")) {
                cleanHost.substringAfter(":").toIntOrNull() ?: 21
            } else {
                21
            }
            val currentHostKey = "$host:$port"

            // Αποθήκευση συνδεδεμένη αποκλειστικά με το συγκεκριμένο host/port
            prefs.edit().apply {
                putString("last_host", hostInput)
                putString("user_$currentHostKey", user)
                putString("pass_$currentHostKey", pass)
                putString("last_user", user)
                putString("last_pass", pass)
                apply()
            }

            if (host.isNotEmpty()) {
                connectToFtp(host, port, user, pass)
            } else {
                Toast.makeText(this, "Παρακαλώ εισάγετε IP", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnScanIp.setOnClickListener {
            scanLocalNetworkForFtp { foundIp ->
                Toast.makeText(this, "Επιλέχθηκε η IP: $foundIp", Toast.LENGTH_SHORT).show()
            }
        }

        if (TransferManager.filesToMove.isNotEmpty()) {
            binding.btnUpload.visibility = View.VISIBLE
        }

        binding.btnUpload.setOnClickListener {
            if (TransferManager.filesToMove.isNotEmpty()) {
                // Εάν υπάρχουν αρχεία στη μνήμη, εκτελούμε επικόλληση (Paste) στον τρέχοντα φάκελο FTP
                executeFtpPaste()
            } else {
                // Αλλιώς, ανοίγει κανονικά ο επιλογέας αρχείων της συσκευής για Upload
                filePickerLauncher.launch("*/*")
            }
        }

        binding.btnBatchDelete.setOnClickListener {
            executeBatchDelete()
        }

        binding.btnBatchCut.setOnClickListener {
            prepareBatchCut()
        }

        binding.btnBatchCopy.setOnClickListener {
            prepareBatchCopy()
        }

        binding.btnMultiSelectToggle.setOnClickListener {
            if (!::fileAdapter.isInitialized) {
                Toast.makeText(this, "Περιμένετε να φορτωθούν τα αρχεία πρώτα", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            isMultiSelectMode = !isMultiSelectMode
            fileAdapter.isInSelectionMode = isMultiSelectMode

            if (!isMultiSelectMode) {
                currentFtpFiles.forEach { it.isSelected = false }
                binding.batchActionsLayout.visibility = View.GONE
                Toast.makeText(this, "Απενεργοποίηση μαζικής επιλογής", Toast.LENGTH_SHORT).show()
            } else {
                binding.batchActionsLayout.visibility = View.VISIBLE
                Toast.makeText(this, "Λειτουργία μαζικής επιλογής ενεργή.", Toast.LENGTH_SHORT).show()
            }

            fileAdapter.notifyDataSetChanged()
            updateActionButtonsVisibility()
        }

        val lastServerUser = prefs.getString("server_user", "admin")
        val lastServerPass = prefs.getString("server_pass", "1234")
        binding.etServerUser.setText(lastServerUser)
        binding.etServerPass.setText(lastServerPass)

        val ip = getWifiIPAddress()
        binding.tvServerInfo.text = "Η IP σου: $ip\n(Port: 2121)"

        binding.btnStartServer.setOnClickListener {
            if (ftpServer == null) {
                prefs.edit().apply {
                    putString("server_user", binding.etServerUser.text.toString())
                    putString("server_pass", binding.etServerPass.text.toString())
                    apply()
                }
                startFtpServer()
            } else {
                stopFtpServer()
            }
        }

        if (!targetHost.isNullOrEmpty()) {
            val cleanHost = targetHost.trim()
            val host = cleanHost.substringBefore(":")
            val port = if (cleanHost.contains(":")) {
                cleanHost.substringAfter(":").toIntOrNull() ?: 21
            } else {
                21
            }
            connectToFtp(host, port, savedUser ?: "", savedPass ?: "")
        }

        binding.btnHome.setOnClickListener {
            val intent = Intent(this, DashboardActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            startActivity(intent)
            finish()
        }

        // Σύγχρονη διαχείριση του Back Button / Gesture
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.ftpRecyclerView.visibility == View.VISIBLE && ftpPathStack.size > 1) {
                    ftpPathStack.pop() // Αφαιρούμε τον τρέχοντα φάκελο
                    val previousPath = ftpPathStack.peek() // Παίρνουμε τον προηγούμενο
                    loadFtpFiles(previousPath)
                } else {
                    // Απενεργοποιούμε προσωρινά το callback και αφήνουμε το σύστημα να κάνει finish() προς το Dashboard
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (TransferManager.filesToMove.isNotEmpty()) {
            binding.btnUpload.visibility = View.VISIBLE
        } else {
            binding.btnUpload.visibility = View.GONE
        }
    }

    // --- ΣΥΝΔΕΣΗ ΜΕ CUSTOM SOCKET FACTORY & MULTI-SUBNET ROUTING ---
    private fun connectToFtp(host: String, port: Int, user: String, pass: String) {
        var cleanHost = host.trim()
        if (cleanHost.contains("(") && cleanHost.contains(")")) {
            cleanHost = cleanHost.substringAfter("(").substringBefore(")").trim()
        }

        val pd = android.app.ProgressDialog(this).apply {
            setMessage("Σύνδεση στο $cleanHost:$port...")
            setCancelable(false)
            show()
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val localAddresses = mutableListOf<InetAddress>()
                try {
                    val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
                    while (interfaces.hasMoreElements()) {
                        val networkInterface = interfaces.nextElement()
                        val addresses = networkInterface.inetAddresses
                        while (addresses.hasMoreElements()) {
                            val addr = addresses.nextElement()
                            if (!addr.isLoopbackAddress && addr is Inet4Address) {
                                val hostAddr = addr.hostAddress ?: ""
                                if (hostAddr.startsWith("192.168.") || hostAddr.startsWith("10.") || hostAddr.startsWith("172.")) {
                                    localAddresses.add(addr)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("FTP_DEBUG", "Σφάλμα ανεύρεσης τοπικών IP: ${e.message}")
                }

                val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager

                fun connectSocketWithRouting(socket: java.net.Socket, targetHost: String?, targetPort: Int) {
                    if (targetHost == null) {
                        socket.connect(java.net.InetSocketAddress(targetPort), 5000)
                        return
                    }
                    val targetPrefix = targetHost.substringBeforeLast(".")
                    val matchingLocal = localAddresses.find { it.hostAddress?.startsWith(targetPrefix) == true } ?: localAddresses.firstOrNull()

                    if (matchingLocal != null) {
                        try {
                            socket.bind(java.net.InetSocketAddress(matchingLocal, 0))
                        } catch (e: Exception) {
                            Log.e("FTP_DEBUG", "Αποτυχία bindSocket: ${e.message}")
                        }
                    }

                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                        try {
                            val networks = connectivityManager.allNetworks
                            for (network in networks) {
                                val lp = connectivityManager.getLinkProperties(network)
                                val hasMatchingIp = lp?.linkAddresses?.any { it.address.hostAddress == matchingLocal?.hostAddress } == true
                                if (hasMatchingIp) {
                                    network.bindSocket(socket)
                                    break
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("FTP_DEBUG", "Σφάλμα bindSocket Network object: ${e.message}")
                        }
                    }
                    socket.connect(java.net.InetSocketAddress(targetHost, targetPort), 5000)
                }

                val ftpSocketFactory = object : javax.net.SocketFactory() {
                    override fun createSocket(): java.net.Socket = java.net.Socket()
                    override fun createSocket(host: String?, port: Int): java.net.Socket {
                        val socket = java.net.Socket()
                        connectSocketWithRouting(socket, host, port)
                        return socket
                    }
                    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): java.net.Socket {
                        val socket = java.net.Socket()
                        if (localHost != null) socket.bind(java.net.InetSocketAddress(localHost, localPort))
                        socket.connect(java.net.InetSocketAddress(host, port), 5000)
                        return socket
                    }
                    override fun createSocket(address: InetAddress?, port: Int): java.net.Socket {
                        val socket = java.net.Socket()
                        connectSocketWithRouting(socket, address?.hostAddress, port)
                        return socket
                    }
                    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): java.net.Socket {
                        val socket = java.net.Socket()
                        if (localAddress != null) socket.bind(java.net.InetSocketAddress(localAddress, localPort))
                        socket.connect(java.net.InetSocketAddress(address, port), 5000)
                        return socket
                    }
                }

                ftpClient.setSocketFactory(ftpSocketFactory)

                val config = org.apache.commons.net.ftp.FTPClientConfig(org.apache.commons.net.ftp.FTPClientConfig.SYST_UNIX)
                config.serverLanguageCode = "en"
                ftpClient.configure(config)
                ftpClient.controlEncoding = "UTF-8"
                ftpClient.autodetectUTF8 = true

                ftpClient.connect(cleanHost, port)
                val loginSuccess = ftpClient.login(user, pass)

                if (loginSuccess) {
                    ftpClient.enterLocalPassiveMode()
                    ftpClient.setFileType(FTP.BINARY_FILE_TYPE)
                    try {
                        ftpClient.sendCommand("OPTS UTF8", "ON")
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }

                    withContext(Dispatchers.Main) {
                        pd.dismiss()
                        binding.cardClient.visibility = View.GONE
                        binding.cardServer.visibility = View.GONE
                        binding.ftpRecyclerView.visibility = View.VISIBLE

                        updatePasteButtonVisibility()
                        ftpPathStack.clear()
                        ftpPathStack.push("/")
                        loadFtpFiles("/")
                        askToSaveFavorite("$cleanHost:$port") // Αποθήκευση και του port στα αγαπημένα αν θες
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        pd.dismiss()
                        Toast.makeText(this@FtpActivity, "Λάθος στοιχεία σύνδεσης", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    pd.dismiss()
                    Toast.makeText(this@FtpActivity, "Σφάλμα Σύνδεσης: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun updatePasteButtonVisibility() {
        val count = TransferManager.filesToMove.size
        if (count > 0) {
            if (TransferManager.sourceIsFtp) {
                binding.btnUpload.setImageResource(android.R.drawable.stat_sys_download)
                binding.btnUpload.contentDescription = "Λήψη αρχείου από FTP ($count)"
            } else {
                binding.btnUpload.setImageResource(android.R.drawable.stat_sys_upload)
                binding.btnUpload.contentDescription = "Ανέβασμα αρχείου στον FTP ($count)"
            }
            binding.btnUpload.visibility = View.VISIBLE
        } else {
            binding.btnUpload.setImageResource(android.R.drawable.ic_menu_upload)
            binding.btnUpload.contentDescription = "Επιλογή αρχείου για ανέβασμα"
            binding.btnUpload.visibility = View.VISIBLE
        }
    }

    private fun loadFtpFiles(path: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val success = ftpClient.changeWorkingDirectory(path)
                if (!success) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@FtpActivity, "Αδυναμία αλλαγής φακέλου", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                currentFtpPath = ftpClient.printWorkingDirectory() ?: path

                val ftpFiles = ftpClient.listFiles()
                val fileList = mutableListOf<FileModel>()

                if (ftpFiles != null) {
                    for (file in ftpFiles) {
                        val fileName = file.name ?: file.rawListing?.substringAfterLast(" ") ?: continue
                        if (fileName != "." && fileName != "..") {
                            val isDir = file.isDirectory
                            val sizeStr = if (isDir) "--" else {
                                val kb = file.size / 1024
                                if (kb < 1) "< 1 KB" else "$kb KB"
                            }
                            val fullPath = if (currentFtpPath == "/") "/$fileName" else "$currentFtpPath/$fileName"

                            fileList.add(FileModel(name = fileName, path = fullPath, isDirectory = isDir, size = sizeStr, isRoot = false))
                        }
                    }
                }

                fileList.sortWith(compareByDescending<FileModel> { it.isDirectory }.thenBy { it.name.lowercase() })

                withContext(Dispatchers.Main) {
                    currentFtpFiles = fileList
                    updatePasteButtonVisibility()
                    updateActionButtonsVisibility()

                    fileAdapter = FileAdapter(
                        files = fileList,
                        isInSelectionMode = isMultiSelectMode,
                        onItemClick = { selectedFile ->
                            if (selectedFile.isDirectory) {
                                ftpPathStack.push(selectedFile.path)
                                loadFtpFiles(selectedFile.path)
                            } else {
                                AlertDialog.Builder(this@FtpActivity)
                                    .setTitle("Λήψη αρχείου")
                                    .setMessage("Θέλετε να κατεβάσετε το ${selectedFile.name};")
                                    .setPositiveButton("Ναι") { _, _ ->
                                        downloadFileWithProgress(selectedFile.path, selectedFile.name)
                                    }
                                    .setNegativeButton("Άκυρο", null)
                                    .show()
                            }
                        },
                        onItemLongClick = { selectedFile ->
                            showFtpFileOptions(selectedFile)
                        },
                        onSelectionChanged = {}
                    )
                    binding.ftpRecyclerView.adapter = fileAdapter
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@FtpActivity, "Σφάλμα λίστας: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                if (ftpClient.isConnected) {
                    ftpClient.logout()
                    ftpClient.disconnect()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun downloadFileWithProgress(remoteFilePath: String, fileName: String) {
        val progressDialog = android.app.ProgressDialog(this).apply {
            setMessage("Λήψη: $fileName...")
            setCancelable(false)
            show()
        }

        val localFile = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), fileName)

        lifecycleScope.launch(Dispatchers.IO) {
            var success = false
            try {
                ftpClient.setFileType(FTP.BINARY_FILE_TYPE)
                java.io.FileOutputStream(localFile).use { outputStream ->
                    success = ftpClient.retrieveFile(remoteFilePath, outputStream)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                if (success) {
                    Toast.makeText(this@FtpActivity, "Η λήψη ολοκληρώθηκε στο Downloads!", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@FtpActivity, "Αποτυχία λήψης. Server Code: ${ftpClient.replyCode}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun showFtpFileOptions(fileModel: FileModel) {
        if (fileModel.isRoot || fileModel.name == "..") return

        val options = if (fileModel.isDirectory) {
            arrayOf("Μετονομασία", "Διαγραφή")
        } else {
            arrayOf("Λήψη αρχείου", "Αντιγραφή", "Μετονομασία", "Διαγραφή", "Αποκοπή")
        }

        AlertDialog.Builder(this)
            .setTitle(fileModel.name)
            .setItems(options) { _, which ->
                if (fileModel.isDirectory) {
                    when (which) {
                        0 -> showRenameDialog(fileModel.path, fileModel.name)
                        1 -> confirmAndDelete(fileModel.path, fileModel.name)
                    }
                } else {
                    when (which) {
                        0 -> downloadFileWithProgress(fileModel.path, fileModel.name)
                        1 -> prepareFtpCopy(fileModel)     // <-- ΝΕΑ ΕΠΙΛΟΓΗ ΑΝΤΙΓΡΑΦΗΣ
                        2 -> showRenameDialog(fileModel.path, fileModel.name)
                        3 -> confirmAndDelete(fileModel.path, fileModel.name)
                        4 -> prepareCut(fileModel)         // Αποκοπή
                    }
                }
            }
            .show()
    }

    private fun prepareFtpCopy(fileModel: FileModel) {
        TransferManager.filesToMove = listOf(fileModel)
        TransferManager.isCut = false
        TransferManager.sourceIsFtp = true
        TransferManager.sourceIsSmb = false
        TransferManager.sourceIsSftp = false

        // Αποθήκευση στοιχείων σύνδεσης FTP
        TransferManager.ftpHost = binding.etHost.text.toString().trim()
        TransferManager.ftpUser = binding.etUser.text.toString()
        TransferManager.ftpPass = binding.etPass.text.toString()

        Toast.makeText(this, "Αντιγράφηκε: ${fileModel.name}", Toast.LENGTH_SHORT).show()

        // ΜΕΤΑΒΑΣΗ ΣΤΟ DASHBOARD (Όπως ακριβώς στη MainActivity)
        val intent = Intent(this, DashboardActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        startActivity(intent)
        finish()
    }

    private fun prepareCut(fileModel: FileModel) {
        TransferManager.filesToMove = listOf(fileModel)
        TransferManager.isCut = true
        TransferManager.sourceIsFtp = true
        TransferManager.sourceIsSmb = false
        TransferManager.sourceIsSftp = false

        // Αποθήκευση στοιχείων σύνδεσης FTP
        TransferManager.ftpHost = binding.etHost.text.toString().trim()
        TransferManager.ftpUser = binding.etUser.text.toString()
        TransferManager.ftpPass = binding.etPass.text.toString()

        Toast.makeText(this, "Επιλέχθηκε για αποκοπή: ${fileModel.name}", Toast.LENGTH_SHORT).show()

        // ΜΕΤΑΒΑΣΗ ΣΤΟ DASHBOARD (Όπως ακριβώς στη MainActivity)
        val intent = Intent(this, DashboardActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        startActivity(intent)
        finish()
    }

    private fun showRenameDialog(remoteFilePath: String, oldName: String) {
        val input = android.widget.EditText(this).apply {
            setText(oldName)
            setSelection(oldName.length)
        }

        AlertDialog.Builder(this)
            .setTitle("Μετονομασία αρχείου")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty() && newName != oldName) {
                    val parentDir = remoteFilePath.substringBeforeLast('/', "")
                    val newRemotePath = if (parentDir.isEmpty()) "/$newName" else "$parentDir/$newName"
                    executeFtpRename(remoteFilePath, newRemotePath, newName)
                }
            }
            .setNegativeButton("Άκυρο", null)
            .show()
    }

    private fun executeFtpRename(oldPath: String, newPath: String, newName: String) {
        val progressDialog = android.app.ProgressDialog(this).apply {
            setMessage("Μετονομασία σε $newName...")
            setCancelable(false)
            show()
        }

        lifecycleScope.launch(Dispatchers.IO) {
            var success = false
            try {
                success = ftpClient.rename(oldPath, newPath)
            } catch (e: Exception) {
                e.printStackTrace()
            }

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                if (success) {
                    Toast.makeText(this@FtpActivity, "Μετονομάστηκε επιτυχώς!", Toast.LENGTH_SHORT).show()
                    loadFtpFiles(currentFtpPath)
                } else {
                    Toast.makeText(this@FtpActivity, "Αποτυχία μετονομασίας. Code: ${ftpClient.replyCode}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun confirmAndDelete(remoteFilePath: String, fileName: String) {
        AlertDialog.Builder(this)
            .setTitle("Διαγραφή αρχείου")
            .setMessage("Θέλετε σίγουρα να διαγράψετε το αρχείο $fileName;")
            .setPositiveButton("Ναι") { _, _ ->
                executeFtpDelete(remoteFilePath, fileName)
            }
            .setNegativeButton("Άκυρο", null)
            .show()
    }

    private fun executeFtpDelete(remoteFilePath: String, fileName: String) {
        val progressDialog = android.app.ProgressDialog(this).apply {
            setMessage("Διαγραφή: $fileName...")
            setCancelable(false)
            show()
        }

        lifecycleScope.launch(Dispatchers.IO) {
            var success = false
            try {
                success = ftpClient.deleteFile(remoteFilePath)
            } catch (e: Exception) {
                e.printStackTrace()
            }

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                if (success) {
                    Toast.makeText(this@FtpActivity, "Το αρχείο διαγράφηκε!", Toast.LENGTH_SHORT).show()
                    loadFtpFiles(currentFtpPath)
                } else {
                    Toast.makeText(this@FtpActivity, "Αποτυχία διαγραφής. Code: ${ftpClient.replyCode}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun askToSaveFavorite(host: String) {
        val prefsFav = getSharedPreferences("favorites", MODE_PRIVATE)
        val savedPaths = prefsFav.getString("paths_ordered", "") ?: ""
        val ftpPath = "ftp://$host"

        if (savedPaths.split("|").any { it.endsWith("*$ftpPath") }) return

        AlertDialog.Builder(this)
            .setTitle("Προσθήκη στα Αγαπημένα")
            .setMessage("Θέλετε να προσθέσετε το $host στα αγαπημένα σας;")
            .setPositiveButton("Ναι") { _, _ ->
                val favoritePaths = if (savedPaths.isEmpty()) mutableListOf() else savedPaths.split("|").toMutableList()
                val entryToSave = "$host*$ftpPath"
                favoritePaths.add(entryToSave)

                prefsFav.edit().putString("paths_ordered", favoritePaths.joinToString("|")).apply()

                val prefsDash = getSharedPreferences("dashboard_pins", MODE_PRIVATE)
                val currentDashString = prefsDash.getString("paths", "") ?: ""
                val currentDashList = currentDashString.split("|").filter { it.isNotEmpty() }.toMutableList()

                if (!currentDashList.contains(entryToSave)) {
                    currentDashList.add(entryToSave)
                    prefsDash.edit().putString("paths", currentDashList.joinToString("|")).apply()
                }

                Toast.makeText(this, "Προστέθηκε παντού!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Όχι", null)
            .show()
    }

    private fun startFtpServer() {
        val user = binding.etServerUser.text.toString()
        val pass = binding.etServerPass.text.toString()

        val serverFactory = org.apache.ftpserver.FtpServerFactory()
        val factory = org.apache.ftpserver.listener.ListenerFactory()
        factory.port = 2121

        serverFactory.addListener("default", factory.createListener())

        val userBuilder = org.apache.ftpserver.usermanager.UserFactory()
        userBuilder.name = user
        userBuilder.password = pass
        userBuilder.homeDirectory = Environment.getExternalStorageDirectory().absolutePath

        val authorities = mutableListOf<org.apache.ftpserver.ftplet.Authority>()
        authorities.add(org.apache.ftpserver.usermanager.impl.WritePermission())
        userBuilder.authorities = authorities

        serverFactory.userManager.save(userBuilder.createUser())

        try {
            ftpServer = serverFactory.createServer()
            ftpServer?.start()

            val ip = getWifiIPAddress()
            binding.tvServerInfo.text = "Server Ενεργός!\nΣύνδεση σε: ftp://$ip:2121"
            binding.btnStartServer.text = "Διακοπή Server"
            binding.btnStartServer.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.RED)

            Toast.makeText(this, "Ο Server ξεκίνησε!", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Σφάλμα: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopFtpServer() {
        ftpServer?.stop()
        ftpServer = null
        binding.tvServerInfo.text = "IP: --"
        binding.btnStartServer.text = "Έναρξη Server"
        binding.btnStartServer.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#4CAF50"))
        Toast.makeText(this, "Ο Server σταμάτησε", Toast.LENGTH_SHORT).show()
    }

    private fun uploadFileToFtp(uri: android.net.Uri) {
        val contentResolver = contentResolver
        val fileName = getFileNameFromUri(uri) ?: "uploaded_file"

        val progressDialog = android.app.ProgressDialog(this).apply {
            setMessage("Ανεβαίνει το αρχείο: $fileName...")
            setCancelable(false)
            show()
        }

        lifecycleScope.launch(Dispatchers.IO) {
            var success = false
            try {
                ftpClient.setFileType(FTP.BINARY_FILE_TYPE)
                val inputStream = contentResolver.openInputStream(uri)
                if (inputStream != null) {
                    val remotePath = if (currentFtpPath == "/") "/$fileName" else "$currentFtpPath/$fileName"
                    success = ftpClient.storeFile(remotePath, inputStream)
                    inputStream.close()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                if (success) {
                    Toast.makeText(this@FtpActivity, "Το αρχείο ανέβηκε με επιτυχία!", Toast.LENGTH_LONG).show()
                    loadFtpFiles(currentFtpPath)
                } else {
                    Toast.makeText(this@FtpActivity, "Αποτυχία ανεβάσματος. Code: ${ftpClient.replyCode}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun getFileNameFromUri(uri: android.net.Uri): String? {
        var name: String? = null
        val cursor = contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1) name = it.getString(nameIndex)
            }
        }
        if (name == null) name = uri.path?.substringAfterLast('/')
        return name
    }

    private fun executeFtpPaste() {
        val count = TransferManager.filesToMove.size
        if (count == 0) return

        val progressDialog = android.app.ProgressDialog(this).apply {
            setMessage("Εκτέλεση επικόλλησης στον FTP ($count αρχεία)...")
            setCancelable(false)
            show()
        }

        lifecycleScope.launch(Dispatchers.IO) {
            var allSuccess = true
            try {
                ftpClient.controlEncoding = "UTF-8"
                ftpClient.setFileType(FTP.BINARY_FILE_TYPE)
                ftpClient.enterLocalPassiveMode()

                TransferManager.filesToMove.forEach { model ->
                    when {
                        // 1. ΠΗΓΗ ΕΙΝΑΙ Ο FTP (Άρα κάνουμε Download τοπικά ή μεταφορά)
                        TransferManager.sourceIsFtp -> {
                            val localDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                            if (!localDir.exists()) localDir.mkdirs()

                            var localFile = File(localDir, model.name)
                            var counter = 1
                            val extension = model.name.substringAfterLast('.', "")
                            val nameWithoutExt = model.name.substringBeforeLast('.', model.name)
                            while (localFile.exists()) {
                                val newName = if (extension.isNotEmpty()) "$nameWithoutExt($counter).$extension" else "$nameWithoutExt($counter)"
                                localFile = File(localDir, newName)
                                counter++
                            }

                            var downloadSuccess = false
                            java.io.FileOutputStream(localFile).use { outputStream ->
                                downloadSuccess = ftpClient.retrieveFile(model.path, outputStream)
                            }

                            if (downloadSuccess) {
                                if (TransferManager.isCut) {
                                    ftpClient.deleteFile(model.path)
                                }
                            } else {
                                allSuccess = false
                            }
                        }

                        // 2. ΠΗΓΗ ΕΙΝΑΙ SMB Ή SFTP (Cross-network μεταφορά προς FTP)
                        TransferManager.sourceIsSmb || TransferManager.sourceIsSftp -> {
                            // Εδώ τα αρχεία έρχονται από άλλον network server.
                            // Δημιουργούμε προσωρινό τοπικό αρχείο cache για τη μεταφορά.
                            val tempFile = File(cacheDir, model.name)

                            // Σημείωση: Αν θέλεις απευθείας stream από SMB/SFTP προς FTP χωρίς τοπικό δίσκο,
                            // μπορούμε να το συνδέσουμε, αλλά το cacheFile εξασφαλίζει 100% σταθερότητα.
                            var fetched = false
                            try {
                                if (TransferManager.sourceIsSmb) {
                                    // Αν έχεις αποθηκευμένη λογική SMB download, την καλείς εδώ.
                                    // Ως απλό fallback, αν η διαδρομή είναι τοπική ή υπάρχει cached:
                                    val srcFile = File(model.path)
                                    if (srcFile.exists()) {
                                        srcFile.copyTo(tempFile, overwrite = true)
                                        fetched = true
                                    }
                                } else {
                                    val srcFile = File(model.path)
                                    if (srcFile.exists()) {
                                        srcFile.copyTo(tempFile, overwrite = true)
                                        fetched = true
                                    }
                                }
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }

                            if (fetched && tempFile.exists()) {
                                val targetPath = if (currentFtpPath.endsWith("/")) "$currentFtpPath${model.name}" else "$currentFtpPath/${model.name}"
                                java.io.FileInputStream(tempFile).use { inputStream ->
                                    val uploadSuccess = ftpClient.storeFile(targetPath, inputStream)
                                    if (!uploadSuccess) allSuccess = false
                                }
                                tempFile.delete()
                            } else {
                                allSuccess = false
                            }
                        }

// 3. ΠΗΓΗ ΕΙΝΑΙ ΤΟΠΙΚΗ ΣΥΣΚΕΥΗ (Upload προς FTP)
                        else -> {
                            val originalPath = model.path
                            val originalFile = java.io.File(originalPath)

                            val tempCacheFile = java.io.File(cacheDir, originalFile.name.ifEmpty { "upload_temp" })

                            if (tempCacheFile.exists()) {
                                tempCacheFile.delete()
                            }

                            val copiedToCache = RootTools.executeSilent("cp -f -- \"$originalPath\" \"${tempCacheFile.absolutePath}\"")
                            val fileToUpload = if (copiedToCache && tempCacheFile.exists()) tempCacheFile else originalFile

                            if (fileToUpload.exists()) {
                                val existingFiles = ftpClient.listFiles()?.map { it.name }?.toSet() ?: emptySet()
                                val targetDir = if (currentFtpPath.endsWith("/")) currentFtpPath else "$currentFtpPath/"

                                val originalName = fileToUpload.name

                                // Ασφαλής έλεγχος: Αν υπάρχει τελεία και δεν είναι αρχείο τύπου .gitignore (κρυφό)
                                val hasExtension = originalName.contains(".") && !originalName.startsWith(".")
                                val extension = if (hasExtension) originalName.substringAfterLast('.', "") else ""
                                val nameWithoutExt = if (hasExtension) originalName.substringBeforeLast('.', originalName) else originalName

                                var finalRemoteName = originalName
                                var counter = 1
                                while (existingFiles.contains(finalRemoteName)) {
                                    finalRemoteName = if (extension.isNotEmpty()) {
                                        "$nameWithoutExt($counter).$extension"
                                    } else {
                                        "$nameWithoutExt($counter)"
                                    }
                                    counter++
                                }

                                val remotePath = if (targetDir == "/") "/$finalRemoteName" else "$targetDir$finalRemoteName"

                                var uploadSuccess = false
                                try {
                                    java.io.FileInputStream(fileToUpload).use { inputStream ->
                                        uploadSuccess = ftpClient.storeFile(remotePath, inputStream)
                                    }
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                }

                                // Καθαρισμός του προσωρινού αρχείου από την cache
                                if (fileToUpload != originalFile && fileToUpload.exists()) {
                                    fileToUpload.delete()
                                }

                                if (uploadSuccess) {
                                    if (TransferManager.isCut) {
                                        RootTools.executeSilent("rm -rf -- \"$originalPath\"")
                                    }
                                } else {
                                    allSuccess = false
                                }
                            } else {
                                Log.e("FTP_UPLOAD", "Αποτυχία εντοπισμού τοπικού αρχείου για ανέβασμα: $originalPath")
                                allSuccess = false
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                allSuccess = false
            }

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                TransferManager.filesToMove = emptyList()
                updatePasteButtonVisibility()

                if (allSuccess) {
                    Toast.makeText(this@FtpActivity, "Η επικόλληση στον FTP ολοκληρώθηκε επιτυχώς!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@FtpActivity, "Κάποιο σφάλμα προέκυψε κατά την επικόλληση.", Toast.LENGTH_LONG).show()
                }

                loadFtpFiles(currentFtpPath)
            }
        }
    }

    private fun getWifiIPAddress(): String {
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address) {
                        val hostAddr = addr.hostAddress
                        if (!hostAddr.startsWith("127.")) return hostAddr
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return "Μη διαθέσιμη"
    }

    private fun scanLocalNetworkForFtp(onIpFound: (String) -> Unit) {
        val myIp = getWifiIPAddress()
        if (myIp == "Μη διαθέσιμη" || myIp.isEmpty()) {
            Toast.makeText(this, "Δεν βρέθηκε ενεργή IP δικτύου", Toast.LENGTH_SHORT).show()
            return
        }

        val progressDialog = android.app.ProgressDialog(this).apply {
            setMessage("Σάρωση όλων των συσκευών στο δίκτυο...")
            setCancelable(false)
            show()
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val foundIps = mutableListOf<String>()
            val executor = Executors.newFixedThreadPool(40)
            val mySubnet = myIp.substringBeforeLast(".")
            val subnetsToScan = mutableSetOf(mySubnet)
            if (mySubnet.startsWith("192.168.")) {
                subnetsToScan.add("192.168.1")
                subnetsToScan.add("192.168.0")
            }

            for (subnet in subnetsToScan) {
                for (i in 1..254) {
                    val targetIp = "$subnet.$i"
                    if (targetIp == myIp) continue

                    executor.submit {
                        val portsToCheck = listOf(21, 2121, 8080, 22)
                        for (port in portsToCheck) {
                            try {
                                val socket = java.net.Socket()
                                socket.connect(java.net.InetSocketAddress(targetIp, port), 250)
                                socket.close()
                                val serverAddress = if (port == 21) targetIp else "$targetIp:$port"
                                synchronized(foundIps) {
                                    if (!foundIps.contains(serverAddress)) foundIps.add(serverAddress)
                                }
                                break
                            } catch (e: Exception) {
                                // Ignored
                            }
                        }
                    }
                }
            }

            executor.shutdown()
            executor.awaitTermination(15, TimeUnit.SECONDS)

            withContext(Dispatchers.Main) {
                progressDialog.dismiss()
                if (foundIps.isNotEmpty()) {
                    val items = foundIps.toTypedArray()
                    AlertDialog.Builder(this@FtpActivity)
                        .setTitle("Βρέθηκαν Servers / Συσκευές")
                        .setItems(items) { _, which ->
                            val selectedFullAddress = items[which]
                            val ipOnly = selectedFullAddress.substringBefore(":")
                            binding.etHost.setText(ipOnly)
                            onIpFound(selectedFullAddress)
                        }
                        .setNegativeButton("Άκυρο", null)
                        .show()
                } else {
                    Toast.makeText(this@FtpActivity, "Δεν βρέθηκαν συσκευές.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun getSelectedFiles(): List<FileModel> = currentFtpFiles.filter { it.isSelected }

    private fun executeBatchDelete() {
        val selectedFiles = currentFtpFiles.filter { it.isSelected }
        if (selectedFiles.isEmpty()) {
            Toast.makeText(this, "Δεν έχετε επιλέξει αρχεία", Toast.LENGTH_SHORT).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Μαζική Διαγραφή")
            .setMessage("Θέλετε σίγουρα να διαγράψετε ${selectedFiles.size} αρχεία;")
            .setPositiveButton("Ναι") { _, _ ->
                val progressDialog = android.app.ProgressDialog(this).apply {
                    setMessage("Μαζική διαγραφή σε εξέλιξη...")
                    setCancelable(false)
                    show()
                }

                lifecycleScope.launch(Dispatchers.IO) {
                    var allSuccess = true
                    try {
                        ftpClient.controlEncoding = "UTF-8"
                        selectedFiles.forEach { model ->
                            val success = if (model.isDirectory) {
                                ftpClient.removeDirectory(model.path)
                            } else {
                                ftpClient.deleteFile(model.path)
                            }
                            if (!success) allSuccess = false
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        allSuccess = false
                    }

                    withContext(Dispatchers.Main) {
                        progressDialog.dismiss()
                        isMultiSelectMode = false
                        fileAdapter.isInSelectionMode = false

                        if (allSuccess) {
                            Toast.makeText(this@FtpActivity, "Η μαζική διαγραφή ολοκληρώθηκε!", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@FtpActivity, "Κάποια αρχεία απέτυχαν.", Toast.LENGTH_LONG).show()
                        }
                        loadFtpFiles(currentFtpPath)
                    }
                }
            }
            .setNegativeButton("Άκυρο", null)
            .show()
    }

    private fun prepareBatchCopy() {
        val selectedFiles = currentFtpFiles.filter { it.isSelected }
        if (selectedFiles.isEmpty()) {
            Toast.makeText(this, "Δεν έχετε επιλέξει αρχεία", Toast.LENGTH_SHORT).show()
            return
        }

        TransferManager.filesToMove = selectedFiles
        TransferManager.isCut = false
        TransferManager.sourceIsFtp = true
        TransferManager.sourceIsSmb = false
        TransferManager.sourceIsSftp = false

        // Αποθήκευση στοιχείων σύνδεσης FTP για χρήση στην επικόλληση
        TransferManager.ftpHost = binding.etHost.text.toString().trim()
        TransferManager.ftpUser = binding.etUser.text.toString()
        TransferManager.ftpPass = binding.etPass.text.toString()

        Toast.makeText(this, "Αντιγράφηκαν ${selectedFiles.size} αρχεία", Toast.LENGTH_SHORT).show()

        // Μετάβαση στο Dashboard για επιλογή προορισμού επικόλλησης
        val intent = Intent(this, DashboardActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        startActivity(intent)
        finish()
    }

    private fun prepareBatchCut() {
        val selectedFiles = currentFtpFiles.filter { it.isSelected }
        if (selectedFiles.isEmpty()) {
            Toast.makeText(this, "Δεν έχετε επιλέξει αρχεία για αποκοπή", Toast.LENGTH_SHORT).show()
            return
        }

        TransferManager.filesToMove = selectedFiles
        TransferManager.isCut = true
        TransferManager.sourceIsFtp = true
        TransferManager.sourceIsSmb = false
        TransferManager.sourceIsSftp = false

        // Αποθήκευση στοιχείων σύνδεσης FTP για χρήση στην επικόλληση
        TransferManager.ftpHost = binding.etHost.text.toString().trim()
        TransferManager.ftpUser = binding.etUser.text.toString()
        TransferManager.ftpPass = binding.etPass.text.toString()

        Toast.makeText(this, "Επιλέχθηκαν ${selectedFiles.size} αρχεία για αποκοπή", Toast.LENGTH_SHORT).show()

        // Μετάβαση στο Dashboard για επιλογή προορισμού επικόλλησης
        val intent = Intent(this, DashboardActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        startActivity(intent)
        finish()
    }

    private fun updateActionButtonsVisibility() {
        if (currentFtpFiles.isNotEmpty()) {
            binding.btnMultiSelectToggle.visibility = View.VISIBLE
        } else {
            binding.btnMultiSelectToggle.visibility = View.GONE
            if (isMultiSelectMode) {
                isMultiSelectMode = false
                fileAdapter.isInSelectionMode = false
            }
        }
    }
}