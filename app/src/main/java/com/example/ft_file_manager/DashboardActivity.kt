package com.example.ft_file_manager

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.text.DecimalFormat
import java.util.Collections
import kotlin.math.log10
import kotlin.math.pow
import com.google.android.material.navigation.NavigationView
import androidx.drawerlayout.widget.DrawerLayout
import com.google.android.material.appbar.MaterialToolbar

class DashboardActivity : AppCompatActivity() {

    private lateinit var recyclerView: RecyclerView
    private val storageItems = mutableListOf<DashboardItem>()
    private lateinit var adapter: DashboardAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_dashboard)

        // 1. Αρχικοποίηση των Views για το Drawer και την Toolbar
        val toolbar =
            findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.dashboardToolbar)
        val drawerLayout =
            findViewById<androidx.drawerlayout.widget.DrawerLayout>(R.id.drawerLayout)
        val navigationView =
            findViewById<com.google.android.material.navigation.NavigationView>(R.id.navigationView)

        // 2. Ρύθμιση Toolbar Navigation (Άνοιγμα Συρταριού)
        toolbar.setNavigationOnClickListener {
            drawerLayout.openDrawer(androidx.core.view.GravityCompat.START)
        }

        // 3. Διαχείριση κλικ στο μενού του Drawer
        navigationView.setNavigationItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_internal -> {
                    // Είσαι ήδη στο Dashboard, απλά κλείσε το συρτάρι
                }

                R.id.nav_root -> {
                    val intent = Intent(this, MainActivity::class.java)
                    intent.putExtra("START_PATH", "/")
                    startActivity(intent)
                }

                R.id.nav_ftp -> {
                    startActivity(Intent(this, FtpActivity::class.java))
                }

                R.id.nav_network -> {
                    startActivity(Intent(this, NetworkClientActivity::class.java))
                }

                R.id.nav_external -> {
                    val sdPath = getExternalSDPath()
                    if (sdPath != null) {
                        val intent = Intent(this, MainActivity::class.java)
                        intent.putExtra("START_PATH", sdPath)
                        startActivity(intent)
                    } else {
                        Toast.makeText(this, "Η SD Card δεν βρέθηκε", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            drawerLayout.closeDrawers()
            true
        }

        // 4. Ρύθμιση RecyclerView και LayoutManager
        recyclerView = findViewById(R.id.dashboardRecyclerView)

        // 1. Ορισμός LayoutManager (όπως τον έχεις)
        val layoutManager = GridLayoutManager(this, 6)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                return when (adapter.getItemViewType(position)) {
                    1 -> 3   // Storage (2 κάρτες ανά σειρά)
                    10 -> 6  // Header (Ολόκληρη σειρά)
                    else -> 2 // Pinned Favorites (3 κάρτες ανά σειρά)
                }
            }
        }
        recyclerView.layoutManager = layoutManager

        // 2. Ρυθμίσεις για Android TV Focus
        if (isAndroidTV()) {
            recyclerView.isFocusable = true
            recyclerView.isFocusableInTouchMode = false
            recyclerView.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS

            // Αφαιρέσαμε την προβληματική γραμμή - το focus θα δουλεύει τέλεια και χωρίς αυτήν!
        }

        // 3. Αρχικοποίηση Adapter
        adapter = DashboardAdapter(storageItems,
            { item -> onItemClick(item) },
            { item -> onLongClick(item) }
        )
        recyclerView.adapter = adapter

        setupDrawerDragAndDrop()
    }

    // Μην ξεχάσεις τη βοηθητική συνάρτηση στο τέλος της Activity:
    private fun isAndroidTV(): Boolean {
        val uiModeManager = getSystemService(UI_MODE_SERVICE) as android.app.UiModeManager
        return uiModeManager.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
    }

    private fun updateDrawerMenu() {
        val navView =
            findViewById<com.google.android.material.navigation.NavigationView>(R.id.navigationView)
        val menu = navView.menu

        // 1. ΚΑΘΑΡΙΣΜΟΣ HEADER (Εικόνα)
        // Σβήνουμε παλιά headers για να μην γεμίσει η οθόνη εικόνες σε κάθε refresh
        while (navView.headerCount > 0) {
            navView.removeHeaderView(navView.getHeaderView(0))
        }
        // Εισαγωγή της εικόνας από το XML που φτιάξαμε
        navView.inflateHeaderView(R.layout.nav_header_favorites)

        // 2. ΚΑΘΑΛΙΚΟΣ ΚΑΘΑΡΙΣΜΟΣ GROUP & ITEM
        // Αφαιρούμε το item και το group για να "ξεπλύνουμε" το SubMenu
        menu.removeItem(R.id.group_favorites)
        menu.removeGroup(R.id.group_favorites)

        val prefs = getSharedPreferences("favorites", MODE_PRIVATE)
        val savedPaths = prefs.getString("paths_ordered", "") ?: ""

        if (savedPaths.isNotEmpty()) {
            // 3. ΔΗΜΙΟΥΡΓΙΑ SUBMENU (Όπως στη Main)
            val favoriteSubMenu = menu.addSubMenu(0, R.id.group_favorites, 100, "ΑΓΑΠΗΜΕΝΑ")

            val entries = savedPaths.split("|").filter { it.isNotEmpty() }
            entries.forEachIndexed { index, entry ->
                val parts = entry.split("*")
                if (parts.size == 2) {
                    val displayName = parts[0]
                    val realPath = parts[1]

                    val menuItem =
                        favoriteSubMenu.add(R.id.group_favorites, index, index, displayName)

                    // Εικονίδιο
                    when {
                        realPath.startsWith("ftp://") -> {
                            menuItem.setIcon(android.R.drawable.ic_menu_share)
                        }
                        realPath.startsWith("smb://") || realPath.startsWith("sftp://") -> {
                            // Χρησιμοποιούμε το ίδιο εικονίδιο (ic_root) και για τα δύο δίκτυα
                            menuItem.setIcon(R.drawable.ic_root)
                        }
                        else -> menuItem.setIcon(R.drawable.ic_folder_yellow)
                    }

// 1. Ρύθμιση του Action View
                    menuItem.setActionView(R.layout.menu_item_favorite)
                    val actionView = menuItem.actionView

                    // 2. Απλό κλικ στο όνομα (ανοίγει το path & επιτρέπει Drag & Drop)
                    menuItem.setOnMenuItemClickListener {
                        handleFavoriteClick(realPath)
                        findViewById<androidx.drawerlayout.widget.DrawerLayout>(R.id.drawerLayout).closeDrawers()
                        true
                    }

                    // 3. Το μενού ανοίγει ΜΟΝΟ από τις τρεις τελείες
                    // Χρησιμοποιούμε cast σε ImageButton για να μην έχουμε σφάλμα
                    actionView?.findViewById<android.widget.ImageButton>(R.id.btnMoreOptions)
                        ?.setOnClickListener { view ->
                            showFavoritePopupMenu(view, entry, index)
                        }

                    // 4. Καθαρισμός LongClickListener από το actionView
                    actionView?.setOnLongClickListener(null)
                }
            } // Τέλος του forEach
        }
    }

    private fun handleFavoriteClick(realPath: String) {
        when {
            realPath.startsWith("ftp://") -> {
                val host = realPath.replace("ftp://", "")
                startActivity(Intent(this, FtpActivity::class.java).putExtra("TARGET_HOST", host))
            }

            realPath.startsWith("smb://") || realPath.startsWith("sftp://") -> {
                val isSftp = realPath.startsWith("sftp://")
                val protocolPrefix = if (isSftp) "sftp://" else "smb://"
                val favoriteLabel = if (isSftp) "SFTP:" else "SMB:"

                val netPrefs = getSharedPreferences("network_settings", MODE_PRIVATE)

                // Τραβάμε τα αποθηκευμένα user/pass
                val savedUser = netPrefs.getString("user_$realPath", null)
                    ?: netPrefs.getString("user_${realPath.removePrefix(protocolPrefix)}", "")
                val savedPass = netPrefs.getString("pass_$realPath", null)
                    ?: netPrefs.getString("pass_${realPath.removePrefix(protocolPrefix)}", "")

                val intent = Intent(this, NetworkClientActivity::class.java).apply {
                    putExtra("TARGET_SMB_PATH", realPath) // Κρατάμε το όνομα για συμβατότητα
                    putExtra("SMB_USER", savedUser)
                    putExtra("SMB_PASS", savedPass)
                    // Εδώ στέλνουμε το label (π.χ. "SFTP: Favorite*sftp://...")
                    putExtra("FAVORITE_SMB_DATA", "$favoriteLabel Favorite*$realPath")
                    // Προσθέτουμε και το PROTOCOL για απόλυτη σιγουριά
                    putExtra("PROTOCOL", if (isSftp) "SFTP" else "SMB")
                }
                startActivity(intent)
            }

            else -> openPath(realPath)
        }
    }

    private fun showFavoritePopupMenu(view: View, entry: String, index: Int) {
        val popup = androidx.appcompat.widget.PopupMenu(this, view)
        popup.menu.add("Μετονομασία")
        popup.menu.add("Διαγραφή")

        popup.setOnMenuItemClickListener { item ->
            when (item.title) {
                "Μετονομασία" -> showRenameFavoriteDialog(entry, index)
                "Διαγραφή" -> showRemoveFavoriteDialog(entry)
            }
            true
        }
        popup.show()
    }

    private fun showRenameFavoriteDialog(oldEntry: String, index: Int) {
        val parts = oldEntry.split("*")
        val currentName = parts[0]
        val path = parts[1]

        val input = android.widget.EditText(this)
        input.setText(currentName)

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Μετονομασία Αγαπημένου")
            .setView(input)
            .setPositiveButton("ΟΚ") { _, _ ->
                val newName = input.text.toString()
                if (newName.isNotEmpty()) {
                    val prefs = getSharedPreferences("favorites", MODE_PRIVATE)
                    val savedPaths = prefs.getString("paths_ordered", "") ?: ""
                    val entries = savedPaths.split("|").toMutableList()

                    // Ενημέρωση της συγκεκριμένης εγγραφής
                    entries[index] = "$newName*$path"

                    prefs.edit().putString("paths_ordered", entries.joinToString("|")).apply()
                    updateDrawerMenu() // Refresh το μενού
                    setupItems()       // Refresh τις κάρτες αν το έχεις κάνει Pin
                }
            }
            .setNegativeButton("Άκυρο", null)
            .show()
    }

    private fun showRemoveFavoriteDialog(entryToRemove: String) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Διαγραφή Αγαπημένου")
            .setMessage("Θέλετε να αφαιρέσετε το '${entryToRemove.split("*")[0]}' από τα αγαπημένα;")
            .setPositiveButton("Διαγραφή") { _, _ ->
                val prefs = getSharedPreferences("favorites", MODE_PRIVATE)
                val savedPaths = prefs.getString("paths_ordered", "") ?: ""

                val newPaths = savedPaths.split("|")
                    .filter { it != entryToRemove && it.isNotEmpty() }
                    .joinToString("|")

                prefs.edit().putString("paths_ordered", newPaths).apply()
                updateDrawerMenu()
                setupItems()
            }
            .setNegativeButton("Άκυρο", null)
            .show()
    }

    // Μην ξεχάσεις να την καλέσεις στην onResume!
    override fun onResume() {
        super.onResume()
        setupItems()
        updateDrawerMenu() // <--- Προσθήκη εδώ
    }

    private fun setupItems() {
        storageItems.clear()

        // --- ΣΕΙΡΑ: Internal, SD Card, Downloads, Root, FTP Server, SMB/SFTP ---

        // 1. Internal (ID 1)
        val internalPath = Environment.getExternalStorageDirectory().absolutePath
        storageItems.add(DashboardItem(1, "Internal Storage", internalPath, R.drawable.ic_phone))

        // 2. SD Card (ID 2)
        val sdPath = getExternalSDPath()
        if (sdPath != null) {
            storageItems.add(DashboardItem(2, "SD Card", sdPath, R.drawable.ic_sd))
        }

        // 3. Downloads (ID 6)
        val downloadsPath = File(Environment.getExternalStorageDirectory(), "Download").absolutePath
        storageItems.add(DashboardItem(6, "Download", downloadsPath, R.drawable.ic_folder_yellow))

        // 4. Root (ID 3)
        storageItems.add(DashboardItem(3, "Root", "/", R.drawable.ic_root))

        // 5. FTP Server (ID 4) - Η εφαρμογή σου ως Server
        storageItems.add(DashboardItem(4, "FTP Server", null, R.drawable.ic_ftp))

        // 6. SMB/SFTP Network (ID 7) - Σύνδεση σε άλλες συσκευές
        storageItems.add(
            DashboardItem(
                7,
                "Network SMB/SFTP",
                "network_global",
                R.drawable.ic_ftp
            )
        ) // Χρησιμοποίησε ένα εικονίδιο δικτύου αν έχεις

// --- 2. Pinned Φακέλων (ID 5) ---
// Διαβάζουμε απευθείας από τα "favorites" (την ίδια πηγή με το Drawer)
        val prefsFav = getSharedPreferences("favorites", MODE_PRIVATE)
        val savedFavs = prefsFav.getString("paths_ordered", "") ?: ""

        if (savedFavs.isNotEmpty()) {
            savedFavs.split("|").forEach { entry ->
                val parts = entry.split("*")
                if (parts.size == 2) {
                    val nameOfFavorite = parts[0]
                    val pathOfFavorite = parts[1]

                    // Έλεγχος αν το αρχείο υπάρχει ή αν είναι δίκτυο
                    if (pathOfFavorite.startsWith("smb://") || pathOfFavorite.startsWith("ftp://") ||
                        pathOfFavorite.startsWith("sftp://") || File(pathOfFavorite).exists()) {

                        val icon = when {
                            pathOfFavorite.startsWith("smb://") || pathOfFavorite.startsWith("sftp://") -> R.drawable.ic_root
                            pathOfFavorite.startsWith("ftp://") -> android.R.drawable.ic_menu_share
                            else -> R.drawable.ic_folder_yellow
                        }

                        // Προσθήκη στη λίστα
                        storageItems.add(DashboardItem(5, nameOfFavorite, pathOfFavorite, icon))
                    }
                }
            }
        }

        // Υπολογισμός χώρου ΜΟΝΟ για όσα είναι τοπικά paths
        storageItems.forEach { updateSpaceInfo(it) }

        adapter.notifyDataSetChanged()

// ΠΡΟΣΘΕΣΕ ΤΟ ΕΔΩ: Μόλις γεμίσει η λίστα, δώσε focus στην 1η κάρτα
        if (isAndroidTV()) {
            recyclerView.post {
                if (storageItems.isNotEmpty()) {
                    recyclerView.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun openPath(path: String) {
        val intent = Intent(this, MainActivity::class.java)
        intent.putExtra("START_PATH", path)
        startActivity(intent)
    }

    private fun updateSpaceInfo(item: DashboardItem) {
        // Προσθήκη ελέγχου για sftp:// ώστε να μην κρασάρει προσπαθώντας να διαβάσει τοπικά
        if (item.path == null ||
            item.id == 4 ||
            item.id == 7 ||
            item.path!!.startsWith("smb://") ||
            item.path!!.startsWith("sftp://") ||
            item.path!!.startsWith("ftp://")) {

            item.totalSpace = ""
            return
        }

        try {
            val file = File(item.path!!)
            if (!file.exists()) return

            val stat = StatFs(item.path)
            val total = stat.blockCountLong * stat.blockSizeLong
            val available = stat.availableBlocksLong * stat.blockSizeLong
            val used = total - available

            item.totalSpace = formatSize(total)
            item.usedSpace = formatSize(used)
            item.percentage = if (total > 0) ((used * 100) / total).toInt() else 0
        } catch (e: Exception) {
            item.totalSpace = "N/A"
        }
    }

    private fun getExternalSDPath(): String? {
        val dirs = getExternalFilesDirs(null)
        for (dir in dirs) {
            if (dir != null && Environment.isExternalStorageRemovable(dir)) {
                val path = dir.absolutePath.split("/Android")[0]
                return if (File(path).exists()) path else null
            }
        }
        return null
    }

    private fun onItemClick(item: DashboardItem) {
        when (item.id) {
            4 -> { // FTP Server (ο δικός σου server)
                startActivity(Intent(this, FtpActivity::class.java))
            }

            7 -> { // Network SMB/SFTP (Client)
                startActivity(Intent(this, NetworkClientActivity::class.java))
            }

            else -> {
                val path = item.path ?: ""

                when {
                    path.startsWith("ftp://") -> {
                        // Καθαρίζουμε το "ftp://" για να περάσουμε μόνο το host
                        val host = path.replace("ftp://", "")
                        startActivity(Intent(this, FtpActivity::class.java).putExtra("TARGET_HOST", host))
                    }

                    path.startsWith("smb://") || path.startsWith("sftp://") -> {
                        val isSftp = path.startsWith("sftp://")
                        val protocolPrefix = if (isSftp) "sftp://" else "smb://"
                        val favoriteLabel = if (isSftp) "SFTP:" else "SMB:"

                        val netPrefs = getSharedPreferences("network_settings", MODE_PRIVATE)

                        // Αναζήτηση credentials με βάση το path
                        val savedUser = netPrefs.getString("user_$path", null)
                            ?: netPrefs.getString("user_${path.removePrefix(protocolPrefix)}", "")

                        val savedPass = netPrefs.getString("pass_$path", null)
                            ?: netPrefs.getString("pass_${path.removePrefix(protocolPrefix)}", "")

                        val intent = Intent(this, NetworkClientActivity::class.java).apply {
                            putExtra("TARGET_SMB_PATH", path)
                            putExtra("SMB_USER", savedUser)
                            putExtra("SMB_PASS", savedPass)
                            // Σημαντικό: Στέλνουμε το σωστό Label για να ξέρει η επόμενη Activity τι να κάνει
                            putExtra("FAVORITE_SMB_DATA", "$favoriteLabel Favorite*$path")
                            // Περνάμε και το PROTOCOL ρητά για σιγουριά
                            putExtra("PROTOCOL", if (isSftp) "SFTP" else "SMB")
                        }
                        startActivity(intent)
                    }

                    else -> {
                        // Κανονικοί τοπικοί φάκελοι
                        val intent = Intent(this, MainActivity::class.java)
                        intent.putExtra("START_PATH", path)
                        startActivity(intent)
                    }
                }
            }
        }
    }

    private fun onLongClick(item: DashboardItem) {
        // Επιτρέπουμε τη διαχείριση (Μετονομασία / Διαγραφή) μόνο για τα Pinned Items (ID 5)
        if (item.id == 5) {
            val options = arrayOf("Μετονομασία", "Αφαίρεση")
            AlertDialog.Builder(this)
                .setTitle(item.title)
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> showRenameDashboardPinDialog(item)
                        1 -> {
                            AlertDialog.Builder(this)
                                .setTitle("Αφαίρεση")
                                .setMessage("Θέλετε να αφαιρέσετε τη συντόμευση '${item.title}' από το Dashboard;")
                                .setPositiveButton("Αφαίρεση") { _, _ ->
                                    removePin(item)
                                }
                                .setNegativeButton("Άκυρο", null)
                                .show()
                        }
                    }
                }
                .show()
        }
    }

    private fun showRenameDashboardPinDialog(item: DashboardItem) {
        val input = android.widget.EditText(this)
        input.setText(item.title)

        AlertDialog.Builder(this)
            .setTitle("Μετονομασία Συντόμευσης")
            .setView(input)
            .setPositiveButton("ΟΚ") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    val oldTitle = item.title
                    val path = item.path ?: return@setPositiveButton

                    // 1. Ενημέρωση SharedPreferences "dashboard_pins"
                    val prefsPins = getSharedPreferences("dashboard_pins", MODE_PRIVATE)
                    val savedPins = prefsPins.getString("paths", "") ?: ""
                    val newPins = savedPins.split("|")
                        .map { entry ->
                            if (entry == "$oldTitle*$path") "$newName*$path" else entry
                        }
                        .joinToString("|")
                    prefsPins.edit().putString("paths", newPins).apply()

                    // 2. Ενημέρωση SharedPreferences "favorites" (για να συγχρονίζεται και το Drawer)
                    val prefsFav = getSharedPreferences("favorites", MODE_PRIVATE)
                    val savedFavs = prefsFav.getString("paths_ordered", "") ?: ""
                    val newFavs = savedFavs.split("|")
                        .map { entry ->
                            if (entry == "$oldTitle*$path") "$newName*$path" else entry
                        }
                        .joinToString("|")
                    prefsFav.edit().putString("paths_ordered", newFavs).apply()

                    // 3. Ανανέωση Dashboard και Drawer
                    setupItems()
                    updateDrawerMenu()
                    Toast.makeText(this, "Μετονομάστηκε επιτυχώς", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Άκυρο", null)
            .show()
    }

    private fun removePin(item: DashboardItem) {
        val entryToRemove = "${item.title}*${item.path}"

        // 1. Αφαίρεση από dashboard_pins
        val prefsPins = getSharedPreferences("dashboard_pins", MODE_PRIVATE)
        val savedPins = prefsPins.getString("paths", "") ?: ""
        val newPins = savedPins.split("|")
            .filter { it != entryToRemove && it.isNotEmpty() }
            .joinToString("|")
        prefsPins.edit().putString("paths", newPins).apply()

        // 2. Αφαίρεση και από favorites (προαιρετικά, αν θες να φεύγει εντελώς από παντού)
        val prefsFav = getSharedPreferences("favorites", MODE_PRIVATE)
        val savedFavs = prefsFav.getString("paths_ordered", "") ?: ""
        val newFavs = savedFavs.split("|")
            .filter { it != entryToRemove && it.isNotEmpty() }
            .joinToString("|")
        prefsFav.edit().putString("paths_ordered", newFavs).apply()

        setupItems() // Refresh Dashboard
        updateDrawerMenu() // Refresh Drawer
    }

    private fun formatSize(size: Long): String {
        if (size <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroups = (log10(size.toDouble()) / log10(1024.0)).toInt()
        return DecimalFormat("#,##0.#").format(size / 1024.0.pow(digitGroups.toDouble())) + " " + units[digitGroups]
    }

    private fun setupDrawerDragAndDrop() {
        val navigationView =
            findViewById<com.google.android.material.navigation.NavigationView>(R.id.navigationView)
        val navRecycler = navigationView.getChildAt(0) as? RecyclerView ?: return

        val itemTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val fromPos = viewHolder.bindingAdapterPosition
                val toPos = target.bindingAdapterPosition

                if (fromPos == RecyclerView.NO_POSITION || toPos == RecyclerView.NO_POSITION)
                    return false

                val adapter = recyclerView.adapter ?: return false
                if (fromPos >= adapter.itemCount || toPos >= adapter.itemCount)
                    return false

                val fromFavIndex = getFavoriteIndexSafe(fromPos)
                val toFavIndex = getFavoriteIndexSafe(toPos)

                if (fromFavIndex == -1 || toFavIndex == -1)
                    return false

                val prefs = getSharedPreferences("favorites", MODE_PRIVATE)
                val favoriteList =
                    prefs.getString("paths_ordered", "")?.split("|")?.filter { it.isNotEmpty() }
                        ?.toMutableList() ?: mutableListOf()

                if (fromFavIndex !in favoriteList.indices || toFavIndex !in favoriteList.indices)
                    return false

                // Swap
                Collections.swap(favoriteList, fromFavIndex, toFavIndex)

                // Save
                val newString = favoriteList.joinToString("|")
                prefs.edit().putString("paths_ordered", newString).apply()
                getSharedPreferences("dashboard_pins", MODE_PRIVATE).edit()
                    .putString("paths", newString).apply()

                adapter.notifyItemMoved(fromPos, toPos)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ) {
                super.clearView(recyclerView, viewHolder)
                updateDrawerMenu()
                setupItems()
            }
        })

        itemTouchHelper.attachToRecyclerView(navRecycler)
    }

    private fun getFavoriteIndexSafe(position: Int): Int {
        val navigationView =
            findViewById<com.google.android.material.navigation.NavigationView>(R.id.navigationView)
        val recycler = navigationView.getChildAt(0) as? RecyclerView ?: return -1
        val viewHolder = recycler.findViewHolderForAdapterPosition(position) ?: return -1
        val itemView = viewHolder.itemView

        val titleView =
            itemView.findViewById<TextView>(com.google.android.material.R.id.design_menu_item_text)
                ?: return -1

        val title = titleView.text?.toString() ?: return -1

        val prefs = getSharedPreferences("favorites", MODE_PRIVATE)
        val favoriteList =
            prefs.getString("paths_ordered", "")?.split("|")?.filter { it.isNotEmpty() } ?: listOf()

        // Βρες το index που ταιριάζει με το displayName
        return favoriteList.indexOfFirst { it.startsWith("$title*") }
    }
}