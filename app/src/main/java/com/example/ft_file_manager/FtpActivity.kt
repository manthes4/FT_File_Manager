package com.example.ft_file_manager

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
import org.apache.commons.net.ftp.FTPFile
import java.io.File
import androidx.appcompat.app.AlertDialog

class FtpActivity : AppCompatActivity() {
    private lateinit var binding: ActivityFtpBinding
    private val ftpClient = FTPClient()
    private var currentFtpPath = "/"
    private var ftpServer: org.apache.ftpserver.FtpServer? = null

    // --- ΟΡΙΣΕ ΑΥΤΕΣ ΤΙΣ ΜΕΤΑΒΛΗΤΕΣ ΕΔΩ (ΣΤΟ CLASS LEVEL) ---
    private var currentFtpFiles: List<FileModel> = listOf()
    private lateinit var fileAdapter: FileAdapter
    private var isMultiSelectMode = false
    private val selectedFilesForBatch = mutableSetOf<FileModel>()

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

        // --- ΛΕΙΤΟΥΡΓΙΑ CLIENT (Σύνδεση σε άλλους) ---

        val lastHost = prefs.getString("last_host", "")
        val lastUser = prefs.getString("last_user", "")
        val lastPass = prefs.getString("last_pass", "")

        val targetHost = intent.getStringExtra("TARGET_HOST")

        if (targetHost != null) {
            binding.etHost.setText(targetHost)
        } else {
            binding.etHost.setText(lastHost)
        }

        binding.etUser.setText(lastUser)
        binding.etPass.setText(lastPass)

        binding.ftpRecyclerView.layoutManager = LinearLayoutManager(this)

        // Κουμπί Σύνδεσης ως Client
        binding.btnConnect.setOnClickListener {
            val host = binding.etHost.text.toString()
            val user = binding.etUser.text.toString()
            val pass = binding.etPass.text.toString()

            prefs.edit().apply {
                putString("last_host", host)
                putString("last_user", user)
                putString("last_pass", pass)
                apply()
            }

            if (host.isNotEmpty()) connectToFtp(host, user, pass)
        }

        // 1. Σύνδεση κουμπιού Σάρωσης IP
        binding.btnScanIp.setOnClickListener {
            scanLocalNetworkForFtp { foundIp ->
                Toast.makeText(this, "Επιλέχθηκε η IP: $foundIp", Toast.LENGTH_SHORT).show()
            }
        }

        // 2. Σύνδεση κουμπιού Upload / Paste
        if (TransferManager.filesToMove.isNotEmpty()) {
            binding.btnUpload.visibility = View.VISIBLE
        }

// Κουμπί Upload / Paste
        binding.btnUpload.setOnClickListener {
            if (TransferManager.filesToMove.isNotEmpty()) {
                // Ελέγχουμε αν πρόκειται για FTP μεταφορά
                executeFtpPaste()
            } else {
                filePickerLauncher.launch("*/*")
            }
        }

// Σύνδεση των 3 νέων κουμπιών μαζικών ενεργειών
        binding.btnBatchDelete.setOnClickListener {
            executeBatchDelete()
        }

        binding.btnBatchCut.setOnClickListener {
            prepareBatchCut()
        }

        binding.btnBatchCopy.setOnClickListener {
            prepareBatchCopy()
        }

// Κουμπί Μαζικής Επιλογής (Ενιαίο και σωστό)
        binding.btnMultiSelectToggle.setOnClickListener {
            Log.d("MULTI_SELECT_DEBUG", "--- Multi-select button clicked ---")
            Log.d("MULTI_SELECT_DEBUG", "Is fileAdapter initialized? ${::fileAdapter.isInitialized}")

            if (!::fileAdapter.isInitialized) {
                Log.e("MULTI_SELECT_DEBUG", "Abort: fileAdapter is NOT initialized yet!")
                Toast.makeText(this, "Περιμένετε να φορτωθούν τα αρχεία πρώτα", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            isMultiSelectMode = !isMultiSelectMode
            fileAdapter.isInSelectionMode = isMultiSelectMode

            Log.d("MULTI_SELECT_DEBUG", "New isMultiSelectMode state: $isMultiSelectMode")

            if (!isMultiSelectMode) {
                // Αν κλείσαμε τη μαζική επιλογή, καθαρίζουμε τα τσεκαρίσματα και ΚΡΥΒΟΥΜΕ τα κουμπιά
                currentFtpFiles.forEach { it.isSelected = false }
                binding.batchActionsLayout.visibility = View.GONE
                Toast.makeText(this, "Απενεργοποίηση μαζικής επιλογής", Toast.LENGTH_SHORT).show()
            } else {
                // Αν ανοίξαμε τη μαζική επιλογή, ΕΜΦΑΝΙΖΟΥΜΕ τα 3 κουμπιά ενέργειας
                binding.batchActionsLayout.visibility = View.VISIBLE
                Toast.makeText(this, "Λειτουργία μαζικής επιλογής ενεργή. Πατήστε τα αρχεία.", Toast.LENGTH_SHORT).show()
            }

            fileAdapter.notifyDataSetChanged()
            updateActionButtonsVisibility()
        }

        // --- ΛΕΙΤΟΥΡΓΙΑ SERVER (Το δικό μου κινητό) ---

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

// ==========================================
        // ΑΥΤΟΜΑΤΗ ΣΥΝΔΕΣΗ ΜΕ ΤΟΥΣ ΠΟΥ ΑΝΟΙΓΕΙ Η ΟΘΟΝΗ
        // ==========================================
        if (!targetHost.isNullOrEmpty()) {
            // Αν έρθαμε από το Dashboard, παίρνουμε τα αποθηκευμένα lastUser και lastPass
            val userToLogin = lastUser ?: ""
            val passToLogin = lastPass ?: ""

            // Καλούμε απευθείας τη σύνδεση
            connectToFtp(targetHost, userToLogin, passToLogin)
        }
    }

    override fun onResume() {
        super.onResume()

        android.util.Log.d("TRANSFER_DEBUG", "onResume called in FtpActivity. Files count: ${TransferManager.filesToMove.size}")

        if (TransferManager.filesToMove.isNotEmpty()) {
            binding.btnUpload.visibility = View.VISIBLE
            android.util.Log.d("TRANSFER_DEBUG", "FORCING btnUpload to VISIBLE")
        } else {
            binding.btnUpload.visibility = View.GONE
            android.util.Log.d("TRANSFER_DEBUG", "Hiding btnUpload (Manager is empty)")
        }
    }

    private fun connectToFtp(host: String, user: String, pass: String) {
        val pd = android.app.ProgressDialog(this)
        pd.setMessage("Σύνδεση στο $host...")
        pd.show()

        Thread {
            try {
                // --- ΕΝΕΡΓΟΠΟΙΗΣΗ UTF-8 ΓΙΑ ΑΣΦΑΛΗ ΟΝΟΜΑΤΑ (Underscores, Ελληνικά κλπ) ---
                val config = org.apache.commons.net.ftp.FTPClientConfig(
                    org.apache.commons.net.ftp.FTPClientConfig.SYST_UNIX
                )
                config.serverLanguageCode = "en" // ή "el" αν ο server είναι ελληνικός
                ftpClient.configure(config)
                ftpClient.controlEncoding = "UTF-8"
                ftpClient.autodetectUTF8 = true
                ftpClient.connect(host, 21)


                val loginSuccess = ftpClient.login(user, pass)

                if (loginSuccess) {
                    ftpClient.enterLocalPassiveMode()
                    ftpClient.setFileType(FTP.BINARY_FILE_TYPE)

                    // Στέλνουμε ρητά εντολή στον FTP Server να επιτρέψει UTF-8 χαρακτήρες
                    try {
                        ftpClient.sendCommand("OPTS UTF8", "ON")
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }

                    runOnUiThread {
                        pd.dismiss()

                        binding.cardClient.visibility = View.GONE
                        binding.cardServer.visibility = View.GONE
                        binding.ftpRecyclerView.visibility = View.VISIBLE

                        // --- ΚΑΛΟΥΜΕ ΕΔΩ ΤΟΝ ΕΛΕΓΧΟ ΓΙΑ ΤΟ PASTE ---
                        updatePasteButtonVisibility()

                        loadFtpFiles("/")
                        askToSaveFavorite(host)
                    }
                } else {
                    runOnUiThread {
                        pd.dismiss()
                        Toast.makeText(this, "Λάθος στοιχεία σύνδεσης", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    pd.dismiss()
                    Toast.makeText(
                        this,
                        "Σφάλμα Σύνδεσης: ${e.localizedMessage}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun updatePasteButtonVisibility() {
        val count = TransferManager.filesToMove.size

        if (count > 0) {
            // Υπάρχουν αρχεία στη μνήμη για μεταφορά/επικόλληση
            if (TransferManager.sourceIsFtp) {
                // ΠΕΡΙΠΤΩΣΗ Α: Έρχονται ΑΠΟ ΤΟΝ FTP (Άρα κάνουμε Λήψη / Download τοπικά)
                binding.btnUpload.setImageResource(android.R.drawable.stat_sys_download) // Ή το δικό σου custom ic_download
                binding.btnUpload.contentDescription = "Λήψη αρχείου από FTP ($count)"
            } else {
                // ΠΕΡΙΠΤΩΣΗ Β: Έρχονται από αλλού (π.χ. Τοπικά) και τα ανεβάζουμε στον FTP (Upload)
                binding.btnUpload.setImageResource(android.R.drawable.stat_sys_upload) // Ή το δικό σου custom ic_upload
                binding.btnUpload.contentDescription = "Ανέβασμα αρχείου στον FTP ($count)"
            }
            binding.btnUpload.visibility = View.VISIBLE
        } else {
            // ΠΕΡΙΠΤΩΣΗ Γ: Καμία ενέργεια / άδειος TransferManager -> Απλό εικονίδιο Upload για επιλογή αρχείου
            binding.btnUpload.setImageResource(android.R.drawable.ic_menu_upload)
            binding.btnUpload.contentDescription = "Επιλογή αρχείου για ανέβασμα"
            binding.btnUpload.visibility = View.VISIBLE
        }
    }

    private fun loadFtpFiles(path: String) {
        Thread {
            try {
                // Διορθωμένο path handling για το FTP
                val success = ftpClient.changeWorkingDirectory(path)
                if (!success) {
                    runOnUiThread {
                        Toast.makeText(this, "Αδυναμία αλλαγής φακέλου", Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }
                currentFtpPath = ftpClient.printWorkingDirectory() ?: path

                // Παίρνουμε τη λίστα των αρχείων
                val ftpFiles = ftpClient.listFiles()
                val fileList = mutableListOf<FileModel>()

                if (ftpFiles != null) {
                    for (file in ftpFiles) {
                        val fileName = file.name ?: file.rawListing?.substringAfterLast(" ") ?: continue

                        if (fileName != "." && fileName != "..") {
                            val isDir = file.isDirectory

                            val sizeStr = if (isDir) {
                                "--"
                            } else {
                                val kb = file.size / 1024
                                if (kb < 1) "< 1 KB" else "$kb KB"
                            }

                            val fullPath = if (currentFtpPath == "/") "/$fileName" else "$currentFtpPath/$fileName"

                            fileList.add(
                                FileModel(
                                    name = fileName,
                                    path = fullPath,
                                    isDirectory = isDir,
                                    size = sizeStr,
                                    isRoot = false
                                )
                            )
                        }
                    }
                }

                fileList.sortWith(compareByDescending<FileModel> { it.isDirectory }.thenBy { it.name.lowercase() })

                runOnUiThread {
                    // 1. Ενημερώνουμε την κλάση-level λίστα για τις μαζικές ενέργειες
                    currentFtpFiles = fileList

                    updatePasteButtonVisibility()
                    updateActionButtonsVisibility()

                    // 2. Αρχικοποιούμε ΣΩΣΤΑ την global μεταβλητή fileAdapter
                    fileAdapter = FileAdapter(
                        files = fileList,
                        isInSelectionMode = isMultiSelectMode, // Διατηρεί το mode αν ήταν ενεργό
                        onItemClick = { selectedFile ->
                            if (selectedFile.isDirectory) {
                                loadFtpFiles(selectedFile.path)
                            } else {
                                AlertDialog.Builder(this)
                                    .setTitle("Λήψη αρχείου")
                                    .setMessage("Θέλετε να κατεβάσετε το ${selectedFile.name};")
                                    .setPositiveButton("Ναι") { _, _ ->
                                        downloadFileWithProgress(
                                            selectedFile.path,
                                            selectedFile.name
                                        )
                                    }
                                    .setNegativeButton("Άκυρο", null)
                                    .show()
                            }
                        },
                        onItemLongClick = { selectedFile ->
                            showFtpFileOptions(selectedFile)
                        },
                        onSelectionChanged = {
                            // Ενέργειες όταν αλλάζει η επιλογή
                        }
                    )

                    binding.ftpRecyclerView.adapter = fileAdapter
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Σφάλμα λίστας: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        Thread {
            if (ftpClient.isConnected) {
                ftpClient.logout()
                ftpClient.disconnect()
            }
        }.start()
    }

    // Τροποποίηση της downloadFile με Progress Bar
    private fun downloadFileWithProgress(remoteFilePath: String, fileName: String) {
        val progressDialog = android.app.ProgressDialog(this)
        progressDialog.setMessage("Λήψη: $fileName...")
        progressDialog.setCancelable(false)
        progressDialog.show()

        // Τοπικό αρχείο στο Downloads
        val localFile = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            fileName
        )

        Thread {
            var success = false
            try {
                // Εξασφαλίζουμε Binary Mode πριν τη λήψη
                ftpClient.setFileType(FTP.BINARY_FILE_TYPE)

                val outputStream = java.io.FileOutputStream(localFile)
                // Χρησιμοποιούμε το remoteFilePath που έρχεται από το FileModel
                success = ftpClient.retrieveFile(remoteFilePath, outputStream)
                outputStream.close()
            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Σφάλμα Thread: ${e.message}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            runOnUiThread {
                progressDialog.dismiss()
                if (success) {
                    Toast.makeText(this, "Η λήψη ολοκληρώθηκε στο Downloads!", Toast.LENGTH_LONG)
                        .show()
                } else {
                    // Αν αποτύχει, ίσως φταίει το path. Δοκιμάζουμε χωρίς το αρχικό "/" αν υπάρχει
                    Toast.makeText(
                        this,
                        "Αποτυχία λήψης. Server Code: ${ftpClient.replyCode}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    // Κάλεσέ το αυτό στο setOnItemLongClickListener της λίστας σου (π.χ. ListView ή RecyclerView adapter)
    fun showFtpFileOptions(fileModel: FileModel) {
        if (fileModel.isRoot || fileModel.name == "..") return

        val options = if (fileModel.isDirectory) {
            arrayOf("Μετονομασία", "Διαγραφή")
        } else {
            arrayOf("Λήψη αρχείου", "Μετονομασία", "Διαγραφή", "Αποκοπή")
        }

        android.app.AlertDialog.Builder(this)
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
                        1 -> showRenameDialog(fileModel.path, fileModel.name)
                        2 -> confirmAndDelete(fileModel.path, fileModel.name)
                        3 -> prepareCut(fileModel) // <-- Τώρα περνάει σωστά ολόκληρο το FileModel!
                    }
                }
            }
            .show()
    }

    // --- ΜΕΤΟΝΟΜΑΣΙΑ ---
    private fun showRenameDialog(remoteFilePath: String, oldName: String) {
        val input = android.widget.EditText(this).apply {
            setText(oldName)
            setSelection(oldName.length)
        }

        android.app.AlertDialog.Builder(this)
            .setTitle("Μετονομασία αρχείου")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty() && newName != oldName) {
                    // Υπολογισμός νέου path διατηρώντας το ίδιο directory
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

        Thread {
            var success = false
            try {
                success = ftpClient.rename(oldPath, newPath)
            } catch (e: Exception) {
                e.printStackTrace()
            }

            runOnUiThread {
                progressDialog.dismiss()
                if (success) {
                    Toast.makeText(this, "Μετονομάστηκε επιτυχώς!", Toast.LENGTH_SHORT).show()
                    loadFtpFiles(currentFtpPath) // Ανανέωση λίστας αρχείων
                } else {
                    Toast.makeText(this, "Αποτυχία μετονομασίας. Server Code: ${ftpClient.replyCode}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // --- ΔΙΑΓΡΑΦΗ ---
    private fun confirmAndDelete(remoteFilePath: String, fileName: String) {
        android.app.AlertDialog.Builder(this)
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

        Thread {
            var success = false
            try {
                success = ftpClient.deleteFile(remoteFilePath)
            } catch (e: Exception) {
                e.printStackTrace()
            }

            runOnUiThread {
                progressDialog.dismiss()
                if (success) {
                    Toast.makeText(this, "Το αρχείο διαγράφηκε!", Toast.LENGTH_SHORT).show()
                    loadFtpFiles(currentFtpPath) // Ανανέωση λίστας
                } else {
                    Toast.makeText(this, "Αποτυχία διαγραφής. Server Code: ${ftpClient.replyCode}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // --- ΑΠΟΚΟΠΗ (Cut) ---
    private fun prepareCut(fileModel: FileModel) {
        TransferManager.filesToMove = listOf(fileModel)
        TransferManager.isCut = true
        TransferManager.sourceIsFtp = true  // <-- Ορίζουμε ότι η πηγή είναι FTP
        TransferManager.sourceIsSmb = false
        TransferManager.sourceIsSftp = false

        Toast.makeText(this, "Επιλέχθηκε για αποκοπή: ${fileModel.name}", Toast.LENGTH_SHORT).show()

        if (TransferManager.filesToMove.isNotEmpty()) {
            binding.btnUpload.visibility = View.VISIBLE
        }
    }

    private fun askToSaveFavorite(host: String) {
        // 1. Φόρτωση των υπαρχόντων favorites για άμεσο έλεγχο
        val prefsFav = getSharedPreferences("favorites", MODE_PRIVATE)
        val savedPaths = prefsFav.getString("paths_ordered", "") ?: ""
        val ftpPath = "ftp://$host"

        // 2. ΕΛΕΓΧΟΣ: Αν το ftpPath περιέχεται ήδη σε κάποιο entry, σταμάτα τη συνάρτηση εδώ
        if (savedPaths.split("|").any { it.endsWith("*$ftpPath") }) {
            // Προαιρετικά: Toast.makeText(this, "Ήδη στα αγαπημένα", Toast.LENGTH_SHORT).show()
            return // Βγαίνουμε από τη συνάρτηση, δεν θα εμφανιστεί το Alert
        }

        // 3. Αν ΔΕΝ υπάρχει, τότε μόνο δείξε το Dialog
        AlertDialog.Builder(this)
            .setTitle("Προσθήκη στα Αγαπημένα")
            .setMessage("Θέλετε να προσθέσετε το $host στα αγαπημένα σας;")
            .setPositiveButton("Ναι") { _, _ ->
                val favoritePaths = if (savedPaths.isEmpty()) mutableListOf<String>()
                else savedPaths.split("|").toMutableList()

                val entryToSave = "$host*$ftpPath"

                // Προσθήκη στη λίστα
                favoritePaths.add(entryToSave)

                // Αποθήκευση στα Favorites (Drawer)
                prefsFav.edit().putString("paths_ordered", favoritePaths.joinToString("|")).apply()

                // Αποθήκευση στο Dashboard (Sync)
                val prefsDash = getSharedPreferences("dashboard_pins", MODE_PRIVATE)
                val currentDashString = prefsDash.getString("paths", "") ?: ""
                val currentDashList =
                    currentDashString.split("|").filter { it.isNotEmpty() }.toMutableList()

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
        factory.port = 2121 // Χρησιμοποιούμε 2121 γιατί το 21 θέλει root στο Android

        serverFactory.addListener("default", factory.createListener())

        // Ρύθμιση Χρήστη
        val userFactory = org.apache.ftpserver.usermanager.impl.WriteRequest()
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
            binding.btnStartServer.backgroundTintList =
                android.content.res.ColorStateList.valueOf(android.graphics.Color.RED)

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
        binding.btnStartServer.backgroundTintList =
            android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#4CAF50"))
        Toast.makeText(this, "Ο Server σταμάτησε", Toast.LENGTH_SHORT).show()
    }

    private fun uploadFileToFtp(uri: android.net.Uri) {
        val contentResolver = contentResolver
        val fileName = getFileNameFromUri(uri) ?: "uploaded_file"

        val progressDialog = android.app.ProgressDialog(this)
        progressDialog.setMessage("Ανεβαίνει το αρχείο: $fileName...")
        progressDialog.setCancelable(false)
        progressDialog.show()

        Thread {
            var success = false
            try {
                ftpClient.setFileType(FTP.BINARY_FILE_TYPE)
                val inputStream = contentResolver.openInputStream(uri)
                if (inputStream != null) {
                    // Ανεβάζουμε το αρχείο στον τρέχοντα φάκελο (currentFtpPath)
                    val remotePath = if (currentFtpPath == "/") "/$fileName" else "$currentFtpPath/$fileName"
                    success = ftpClient.storeFile(remotePath, inputStream)
                    inputStream.close()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            runOnUiThread {
                progressDialog.dismiss()
                if (success) {
                    Toast.makeText(this, "Το αρχείο ανέβηκε με επιτυχία!", Toast.LENGTH_LONG).show()
                    // Ανανέωση λίστας φακέλου για να φανεί το νέο αρχείο
                    loadFtpFiles(currentFtpPath)
                } else {
                    Toast.makeText(this, "Αποτυχία ανεβάσματος. Κωδικός: ${ftpClient.replyCode}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // Βοηθητική συνάρτηση για να παίρνουμε το όνομα του αρχείου από το Uri
    private fun getFileNameFromUri(uri: android.net.Uri): String? {
        var name: String? = null
        val cursor = contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1) {
                    name = it.getString(nameIndex)
                }
            }
        }
        if (name == null) {
            name = uri.path?.substringAfterLast('/')
        }
        return name
    }

    private fun executeFtpPaste() {
        val progressDialog = android.app.ProgressDialog(this).apply {
            setMessage("Εκτέλεση επικόλλησης στον FTP...")
            setCancelable(false)
            show()
        }

        Thread {
            var allSuccess = true
            try {
                ftpClient.controlEncoding = "UTF-8"
                ftpClient.setFileType(org.apache.commons.net.ftp.FTP.BINARY_FILE_TYPE)
                ftpClient.enterLocalPassiveMode()

                TransferManager.filesToMove.forEach { model ->
                    // ΕΛΕΓΧΟΣ: Αν προέρχεται από FTP (Download προς συσκευή)
                    if (TransferManager.sourceIsFtp) {
                        val localDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                        if (!localDir.exists()) localDir.mkdirs()

                        var localFile = java.io.File(localDir, model.name)
                        var counter = 1
                        val extension = model.name.substringAfterLast('.', "")
                        val nameWithoutExt = model.name.substringBeforeLast('.', model.name)
                        while (localFile.exists()) {
                            val newName = if (extension.isNotEmpty()) "$nameWithoutExt($counter).$extension" else "$nameWithoutExt($counter)"
                            localFile = java.io.File(localDir, newName)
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

                    } else {
                        // ΑΛΛΙΩΣ: Προέρχεται από τη συσκευή και πάει ΠΡΟΣ ΤΟΝ FTP (Upload)
                        val localFile = java.io.File(model.path)

                        if (localFile.exists()) {
                            val existingFiles = ftpClient.listFiles().map { it.name }.toSet()
                            val targetDir = if (currentFtpPath.endsWith("/")) currentFtpPath else "$currentFtpPath/"

                            val originalName = localFile.name
                            val extension = originalName.substringAfterLast('.', "")
                            val nameWithoutExt = originalName.substringBeforeLast('.', originalName)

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
                            java.io.FileInputStream(localFile).use { inputStream ->
                                uploadSuccess = ftpClient.storeFile(remotePath, inputStream)
                            }

                            if (uploadSuccess) {
                                if (TransferManager.isCut) {
                                    localFile.delete()
                                }
                            } else {
                                allSuccess = false
                            }
                        } else {
                            allSuccess = false
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                allSuccess = false
            }

            runOnUiThread {
                progressDialog.dismiss()
                TransferManager.filesToMove = emptyList()
                updatePasteButtonVisibility()

                if (allSuccess) {
                    Toast.makeText(this, "Η μεταφορά ολοκληρώθηκε επιτυχώς!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Κάποιο σφάλμα προέκυψε κατά τη μεταφορά.", Toast.LENGTH_LONG).show()
                }

                loadFtpFiles(currentFtpPath)
            }
        }.start()
    }

    // Μια συνάρτηση αυτόματης σύνδεσης για τα Pinned items
    private fun connectToFtpAutomatically(host: String, user: String, pass: String) {
        val pd = android.app.ProgressDialog(this)
        pd.setMessage("Αυτόματη σύνδεση στο $host...")
        pd.show()

        Thread {
            try {
                ftpClient.controlEncoding = "UTF-8"
                ftpClient.autodetectUTF8 = true
                ftpClient.connect(host, 21)
                val loginSuccess = ftpClient.login(user, pass)

                if (loginSuccess) {
                    ftpClient.enterLocalPassiveMode()
                    ftpClient.setFileType(org.apache.commons.net.ftp.FTP.BINARY_FILE_TYPE)

                    runOnUiThread {
                        pd.dismiss()
                        binding.cardClient.visibility = View.GONE
                        binding.cardServer.visibility = View.GONE
                        binding.ftpRecyclerView.visibility = View.VISIBLE

                        // Εμφάνιση κουμπιού upload/paste αν υπάρχουν αρχεία στη μνήμη
                        if (TransferManager.filesToMove.isNotEmpty()) {
                            binding.btnUpload.visibility = View.VISIBLE
                        }

                        // ΣΩΣΤΟ: Ξεκινάμε πάντα από το root "/" και όχι από λάθος URL!
                        loadFtpFiles("/")
                    }
                } else {
                    runOnUiThread {
                        pd.dismiss()
                        Toast.makeText(this, "Απέτυχε η αυτόματη σύνδεση (Λάθος στοιχεία)", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    pd.dismiss()
                    Toast.makeText(this, "Σφάλμα: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun getWifiIPAddress(): String {
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                android.util.Log.d("FtpScan", "Interface: ${iface.name}, Up: ${iface.isUp}, Loopback: ${iface.isLoopback}")
                if (iface.isLoopback || !iface.isUp) continue

                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    android.util.Log.d("FtpScan", "  -> IP found: ${addr.hostAddress}")
                    if (addr is java.net.Inet4Address) {
                        val hostAddr = addr.hostAddress
                        // Αποφυγή του localhost
                        if (!hostAddr.startsWith("127.")) {
                            android.util.Log.d("FtpScan", "SELECTED IP for scanning: $hostAddr")
                            return hostAddr
                        }
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("FtpScan", "Error getting IP: ${e.message}")
        }
        return "Μη διαθέσιμη"
    }

    private fun scanLocalNetworkForFtp(onIpFound: (String) -> Unit) {
        val myIp = getWifiIPAddress()
        android.util.Log.d("FtpScan", "=== ΕΝΑΡΞΗ ΠΛΗΡΟΥΣ ΣΑΡΩΣΗΣ LAN ===")
        android.util.Log.d("FtpScan", "Η IP μου: $myIp")

        if (myIp == "Μη διαθέσιμη" || myIp.isEmpty()) {
            Toast.makeText(this, "Δεν βρέθηκε ενεργή IP δικτύου", Toast.LENGTH_SHORT).show()
            return
        }

        val progressDialog = android.app.ProgressDialog(this)
        progressDialog.setMessage("Σάρωση όλων των συσκευών στο δίκτυο...")
        progressDialog.setCancelable(false)
        progressDialog.show()

        Thread {
            val foundIps = mutableListOf<String>()
            val executor = java.util.concurrent.Executors.newFixedThreadPool(40)

            // Δυναμικός εντοπισμός υποδικτύων προς σάρωση:
            // 1. Το δικό μας υποδίκτυο (π.χ. 192.168.10.)
            val mySubnet = myIp.substringBeforeLast(".")

            // 2. Το κλασικό υποδίκτυο του router αν είμαστε σε extender (192.168.1. και 192.168.0.)
            val subnetsToScan = mutableSetOf(mySubnet)
            if (mySubnet.startsWith("192.168.")) {
                subnetsToScan.add("192.168.1")
                subnetsToScan.add("192.168.0")
            }

            android.util.Log.d("FtpScan", "Υποδίκτυα προς σάρωση: $subnetsToScan")

            for (subnet in subnetsToScan) {
                for (i in 1..254) {
                    val targetIp = "$subnet.$i"
                    if (targetIp == myIp) continue

                    executor.submit {
                        // Ελέγχουμε τις standard θύρες FTP αλλά και άλλες γνωστές θύρες server
                        val portsToCheck = listOf(21, 2121, 8080, 22)
                        for (port in portsToCheck) {
                            try {
                                val socket = java.net.Socket()
                                // Μικρό timeout 250ms για να σκανάρει γρήγορα και τα 254x2 IPs
                                socket.connect(java.net.InetSocketAddress(targetIp, port), 250)
                                socket.close()

                                val serverAddress = if (port == 21) targetIp else "$targetIp:$port"
                                android.util.Log.d("FtpScan", ">>> ΒΡΕΘΗΚΕ ΣΥΣΚΕΥΗ/SERVER στο: $serverAddress")

                                synchronized(foundIps) {
                                    if (!foundIps.contains(serverAddress)) {
                                        foundIps.add(serverAddress)
                                    }
                                }
                                break
                            } catch (e: Exception) {
                                // Δεν υπάρχει ανοιχτή πόρτα εδώ
                            }
                        }
                    }
                }
            }

            executor.shutdown()
            executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)

            runOnUiThread {
                progressDialog.dismiss()
                if (foundIps.isNotEmpty()) {
                    val items = foundIps.toTypedArray()
                    AlertDialog.Builder(this)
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
                    Toast.makeText(this, "Δεν βρέθηκαν συσκευές. Ελέγξτε αν είναι ενεργό το AP Isolation στο Extender.", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // Λήψη όλων των επιλεγμένων αρχείων
    private fun getSelectedFiles(): List<FileModel> {
        return currentFtpFiles.filter { it.isSelected }
    }

    // --- ΜΑΖΙΚΗ ΔΙΑΓΡΑΦΗ ---
    private fun executeBatchDelete() {
        val selectedFiles = currentFtpFiles.filter { it.isSelected }

        // --- ΠΡΟΣΘΕΣΕ ΑΥΤΑ ΤΑ LOGS ΓΙΑ ΝΑ ΔΟΥΜΕ ΤΙ ΕΠΙΛΕΧΘΗΚΕ ---
        android.util.Log.d("BATCH_DELETE", "Συνολικά επιλεγμένα αρχεία για διαγραφή: ${selectedFiles.size}")
        selectedFiles.forEach {
            android.util.Log.d("BATCH_DELETE", "Θα διαγραφεί το αρχείο: ${it.name} (Path: ${it.path})")
        }

        if (selectedFiles.isEmpty()) {
            Toast.makeText(this, "Δεν έχετε επιλέξει αρχεία", Toast.LENGTH_SHORT).show()
            return
        }

        android.app.AlertDialog.Builder(this)
            .setTitle("Μαζική Διαγραφή")
            .setMessage("Θέλετε σίγουρα να διαγράψετε ${selectedFiles.size} αρχεία;")
            .setPositiveButton("Ναι") { _, _ ->
                val progressDialog = android.app.ProgressDialog(this).apply {
                    setMessage("Μαζική διαγραφή σε εξέλιξη...")
                    setCancelable(false)
                    show()
                }

                Thread {
                    var allSuccess = true
                    try {
                        ftpClient.controlEncoding = "UTF-8"

                        selectedFiles.forEach { model ->
                            android.util.Log.d("BATCH_DELETE", "Εκτέλεση deleteFile για: ${model.path}")

                            // ΠΡΟΣΟΧΗ: Αν το αρχείο είναι φάκελος, ο Apache FTPClient θέλει removeDirectory!
                            val success = if (model.isDirectory) {
                                ftpClient.removeDirectory(model.path)
                            } else {
                                ftpClient.deleteFile(model.path)
                            }

                            android.util.Log.d("BATCH_DELETE", "Αποτέλεσμα διαγραφής για ${model.name}: $success")
                            if (!success) {
                                allSuccess = false
                            }
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        allSuccess = false
                    }

                    runOnUiThread {
                        progressDialog.dismiss()
                        isMultiSelectMode = false
                        fileAdapter.isInSelectionMode = false

                        if (allSuccess) {
                            Toast.makeText(this, "Η μαζική διαγραφή ολοκληρώθηκε!", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Κάποια αρχεία απέτυχαν να διαγραφούν.", Toast.LENGTH_LONG).show()
                        }

                        loadFtpFiles(currentFtpPath)
                    }
                }.start()
            }
            .setNegativeButton("Άκυρο", null)
            .show()
    }

    // --- ΜΑΖΙΚΗ ΑΠΟΚΟΠΗ (Cut) ---
    private fun prepareBatchCut() {
        // 1. Παίρνουμε ΟΛΑ τα αρχεία που έχει τσεκάρει ο χρήστης
        val selectedFiles = currentFtpFiles.filter { it.isSelected }

        if (selectedFiles.isEmpty()) {
            Toast.makeText(this, "Δεν έχετε επιλέξει αρχεία για αποκοπή", Toast.LENGTH_SHORT).show()
            return
        }

        android.app.AlertDialog.Builder(this)
            .setTitle("Μαζική Αποκοπή")
            .setMessage("Θέλετε να μεταφέρετε (download & delete) ${selectedFiles.size} αρχεία στη συσκευή σας;")
            .setPositiveButton("Ναι") { _, _ ->

                // Δημιουργία ProgressDialog για να δείχνουμε την πρόοδο
                val progressDialog = android.app.ProgressDialog(this).apply {
                    setMessage("Προετοιμασία λήψης...")
                    setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL)
                    isIndeterminate = false
                    max = selectedFiles.size
                    progress = 0
                    setCancelable(false)
                    show()
                }

                Thread {
                    var successCount = 0
                    var failCount = 0

                    // Ορίζουμε τον τοπικό φάκελο λήψης (π.χ. στον φάκελο Download της συσκευής)
                    val downloadDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)

                    for ((index, fileModel) in selectedFiles.withIndex()) {
                        try {
                            runOnUiThread {
                                progressDialog.setMessage("Λήψη: ${fileModel.name} (${index + 1}/${selectedFiles.size})")
                            }

                            // --- ΒΗΜΑ 1: Download του αρχείου τοπικά ---
                            val localFile = java.io.File(downloadDir, fileModel.name)
                            val outputStream = java.io.FileOutputStream(localFile)

                            // Χρησιμοποιούμε τη μέθοδο ανάκτησης/λήψης του FTP client σου
                            val downloaded = ftpClient.retrieveFile(fileModel.path, outputStream)
                            outputStream.close()

                            if (downloaded) {
                                // --- ΒΗΜΑ 2: Αν πέτυχε το download, διαγράφουμε το αρχείο από τον FTP ---
                                val deleted = if (fileModel.isDirectory) {
                                    ftpClient.removeDirectory(fileModel.path)
                                } else {
                                    ftpClient.deleteFile(fileModel.path)
                                }

                                if (deleted) {
                                    successCount++
                                } else {
                                    failCount++
                                }
                            } else {
                                failCount++
                            }

                        } catch (e: Exception) {
                            e.printStackTrace()
                            failCount++
                        }

                        // Ενημέρωση προόδου στο UI
                        runOnUiThread {
                            progressDialog.progress = index + 1
                        }
                    }

                    // Όταν τελειώσουν όλα, κλείνουμε το dialog και ενημερώνουμε τον χρήστη
                    runOnUiThread {
                        progressDialog.dismiss()

                        // Κλείνουμε το multi-select mode και κρύβουμε τα κουμπιά
                        isMultiSelectMode = false
                        if (::fileAdapter.isInitialized) {
                            fileAdapter.isInSelectionMode = false
                        }
                        binding.batchActionsLayout.visibility = View.GONE

                        Toast.makeText(
                            this,
                            "Ολοκληρώθηκε! Επιτυχίες: $successCount, Αποτυχίες: $failCount",
                            Toast.LENGTH_LONG
                        ).show()

                        // Επαναφόρτωση λίστας FTP για να φύγουν τα διαγραμμένα αρχεία
                        loadFtpFiles(currentFtpPath)
                    }
                }.start()
            }
            .setNegativeButton("Άκυρο", null)
            .show()
    }

    // --- ΜΑΖΙΚΗ ΑΝΤΙΓΡΑΦΗ (Copy) ---
    private fun prepareBatchCopy() {
        val selected = getSelectedFiles()
        if (selected.isEmpty()) {
            Toast.makeText(this, "Δεν έχετε επιλέξει αρχεία", Toast.LENGTH_SHORT).show()
            return
        }

        TransferManager.filesToMove = selected
        TransferManager.isCut = false // Αντιγραφή
        TransferManager.sourceIsFtp = true
        TransferManager.sourceIsSmb = false
        TransferManager.sourceIsSftp = false

        Toast.makeText(this, "${selected.size} αρχεία επιλέχθηκαν για αντιγραφή", Toast.LENGTH_SHORT).show()

        isMultiSelectMode = false
        fileAdapter.isInSelectionMode = false
        currentFtpFiles.forEach { it.isSelected = false }
        fileAdapter.notifyDataSetChanged()

        updatePasteButtonVisibility()
    }

    private fun updateActionButtonsVisibility() {
        // Εμφάνιση του κουμπιού μαζικής επιλογής μόνο αν η λίστα αρχείων δεν είναι άδεια
        if (currentFtpFiles.isNotEmpty()) {
            binding.btnMultiSelectToggle.visibility = View.VISIBLE
        } else {
            binding.btnMultiSelectToggle.visibility = View.GONE
            // Αν αδειάσει η λίστα, κλείνουμε και το multi-select mode
            if (isMultiSelectMode) {
                isMultiSelectMode = false
                fileAdapter.isInSelectionMode = false
            }
        }
    }
}