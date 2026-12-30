package com.goldenduck.scoring

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.signature.ObjectKey
import com.goldenduck.scoring.AppDatabase.Companion.getInstance
import com.goldenduck.scoring.RankingRegistry.applyPrestige
import com.goldenduck.scoring.RankingRegistry.refresh
import com.facebook.shimmer.ShimmerFrameLayout
import com.google.android.material.imageview.ShapeableImageView
import com.google.firebase.firestore.ListenerRegistration
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PlayerListActivity : BaseActivity() {
    private var recyclerView: RecyclerView? = null
    private var adapter: PlayerAdapter? = null
    private var db: AppDatabase? = null
    private var playerListener: ListenerRegistration? = null

    private var pendingName = ""
    private var pendingJersey = ""
    private var pendingPhotoUri: String? = null
    private var currentCameraUri: Uri? = null
    private var currentDialogPreview: ImageView? = null

    private val pickMedia: ActivityResultLauncher<PickVisualMediaRequest> =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                val savedPath = PhotoUtils.savePhoto(this, uri)
                if (savedPath != null) handleImageResult(savedPath)
            }
        }

    private val takePicture: ActivityResultLauncher<Uri> =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            if (success && currentCameraUri != null) {
                val savedPath = PhotoUtils.savePhoto(this, currentCameraUri!!)
                if (savedPath != null) handleImageResult(savedPath)
            }
        }

    private val globalSearchLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val player = result.data?.getSerializableExtra("selected_player") as? PlayerEntity
            if (player != null) {
                importPlayer(player)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_player_list)

            findViewById<View>(R.id.btnBackPlayerList)?.setOnClickListener { finish() }
            findViewById<TextView>(R.id.tvPlayerListSubtitle)?.apply {
                text = getString(R.string.players_subtitle)
                visibility = View.VISIBLE
            }

            db = getInstance(this)
            recyclerView = findViewById(R.id.playerRecyclerView)
            recyclerView?.layoutManager = LinearLayoutManager(this)

            findViewById<View>(R.id.fabAddPlayer).setOnClickListener { showAddPlayerDialog() }

            val compareClickListener = View.OnClickListener {
                startActivity(Intent(this, PlayerCompareActivity::class.java))
            }
            findViewById<View>(R.id.btnComparePlayers)?.setOnClickListener(compareClickListener)
            findViewById<View>(R.id.cardComparePlayers)?.setOnClickListener(compareClickListener)

            val importClickListener = View.OnClickListener {
                globalSearchLauncher.launch(Intent(this, GlobalSearchActivity::class.java))
            }
            findViewById<View>(R.id.btnImportPlayer)?.setOnClickListener(importClickListener)
            findViewById<View>(R.id.cardImportPlayer)?.setOnClickListener(importClickListener)

            // 1. Immediately load players from local cache (< 30ms)
            loadLocalPlayers()

            // 2. Refresh rankings in background and update badges without blocking UI
            refresh(this, object : RankingRegistry.OnRankingsLoaded {
                override fun onLoaded() {
                    if (!isFinishing && !isDestroyed) {
                        runOnUiThread {
                            adapter?.notifyDataSetChanged()
                        }
                    }
                }
            })
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "Player List initialization error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun handleImageResult(uriString: String) {
        pendingPhotoUri = uriString
        // Update the preview image if dialog is still open
        currentDialogPreview?.let { preview ->
            try {
                preview.setImageURI(Uri.parse(uriString))
            } catch (e: Exception) {
                Log.e("PlayerList", "Failed to load photo: ${e.message}")
            }
        }
        Toast.makeText(this, "Photo captured.", Toast.LENGTH_SHORT).show()
        pendingName = ""
        pendingJersey = ""
    }

    override fun onPause() {
        playerListener?.remove()
        playerListener = null
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        loadLocalPlayers()
    }

    private fun loadLocalPlayers() {
        val gId = GullySyncManager.getCurrentGullyId(this) ?: "local"
        AppDatabase.ioExecutor.execute {
            try {
                fun fetchAndPostPlayers() {
                    val dbInstance = db ?: getInstance(this)
                    val playersListFromDb = dbInstance.playerDao().getAllPlayersByGully(gId)
                    val playersList = ArrayList(playersListFromDb?.filterNotNull() ?: emptyList())

                    val overallRankings = dbInstance.statsDao().getOverallRankings(gId) ?: emptyList()
                    val overallScoreMap = overallRankings.filterNotNull().associate { (it.playerId ?: "") to it.total }

                    val prestigeMap = playersList.associate { (it?.id ?: "") to getPrestigeScore(it?.id) }
                    playersList.sortWith { p1, p2 ->
                        if (p1 == null && p2 == null) return@sortWith 0
                        if (p1 == null) return@sortWith 1
                        if (p2 == null) return@sortWith -1

                        val score1 = prestigeMap[p1.id] ?: 0
                        val score2 = prestigeMap[p2.id] ?: 0

                        if (score1 != score2) {
                            return@sortWith score2.compareTo(score1) // Higher badge score comes first
                        }

                        val overall1 = overallScoreMap[p1.id] ?: 0
                        val overall2 = overallScoreMap[p2.id] ?: 0

                        if (overall1 != overall2) {
                            return@sortWith overall2.compareTo(overall1) // Higher overall points come first
                        }

                        p1.createdAt.compareTo(p2.createdAt)
                    }

                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            updateUI(playersList)
                        }
                    }
                }

                // 1. Immediately display players from local cache
                fetchAndPostPlayers()

                // 2. Perform background photo check & sync without freezing the UI
                val updated = PhotoUtils.syncAllPlayerPhotos(this)
                if (updated) {
                    fetchAndPostPlayers()
                }
            } catch (e: Exception) {
                Log.e("PLAYER_LIST", "Error loading players: ${e.message}")
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        updateUI(mutableListOf())
                    }
                }
            }
        }
    }

    private fun getPrestigeScore(playerId: String?): Int {
        if (playerId.isNullOrEmpty()) return 0
        var maxScore = 0

        // Tier 1: #1 Leaders (1st Place Badges)
        if (playerId == RankingRegistry.topOverallId) maxScore = maxOf(maxScore, 100)
        if (playerId == RankingRegistry.topBattingId) maxScore = maxOf(maxScore, 90)
        if (playerId == RankingRegistry.topBowlingId) maxScore = maxOf(maxScore, 80)

        // Tier 2: #2 Leaders (2nd Place Badges)
        val ovIdx = RankingRegistry.top3OverallIds.indexOf(playerId)
        if (ovIdx == 1) maxScore = maxOf(maxScore, 70)
        val batIdx = RankingRegistry.top3BattingIds.indexOf(playerId)
        if (batIdx == 1) maxScore = maxOf(maxScore, 60)
        val bowlIdx = RankingRegistry.top3BowlingIds.indexOf(playerId)
        if (bowlIdx == 1) maxScore = maxOf(maxScore, 50)

        // Tier 3: #3 Leaders (3rd Place Badges)
        if (ovIdx == 2) maxScore = maxOf(maxScore, 40)
        if (batIdx == 2) maxScore = maxOf(maxScore, 30)
        if (bowlIdx == 2) maxScore = maxOf(maxScore, 20)

        return maxScore
    }

    private fun updateUI(players: MutableList<PlayerEntity?>) {
        val v = findViewById<View>(android.R.id.content)
        val shimmer = v.findViewById<ShimmerFrameLayout>(R.id.shimmerPlayerList)
        shimmer?.let {
            it.stopShimmer()
            it.visibility = View.GONE
        }
        recyclerView?.visibility = View.VISIBLE

        val empty = v.findViewById<View>(R.id.layoutEmptyPlayers)
        empty?.visibility = if (players.isEmpty()) View.VISIBLE else View.GONE

        if (adapter == null) {
            adapter = PlayerAdapter(players)
            recyclerView?.adapter = adapter
        } else {
            adapter?.updateData(players)
        }
    }

    private fun showAddPlayerDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_add_player, null)
        val nameInput = view.findViewById<EditText>(R.id.playerNameInput)
        val jerseyInput = view.findViewById<EditText>(R.id.playerJerseyInput)
        val quickAdd = view.findViewById<AutoCompleteTextView>(R.id.quickAddInput)
        val preview = view.findViewById<ImageView>(R.id.ivDialogPreview)
        
        currentDialogPreview = preview

        view.findViewById<View>(R.id.quickAddContainer)?.visibility = View.GONE
        view.findViewById<View>(R.id.quickAddDivider)?.visibility = View.GONE

        quickAdd.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (s.length >= 1) {
                    val gId = GullySyncManager.getCurrentGullyId(this@PlayerListActivity) ?: "local"
                    AppDatabase.ioExecutor.execute {
                        val matches = db?.playerDao()?.getPlayersByJerseyByGully(s.toString(), gId)?.filterNotNull() ?: ArrayList()
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            val names = matches.filterNotNull().map { "${it.name} (${it.jerseyNumber})" }
                            val qAdapter = ArrayAdapter(this@PlayerListActivity, android.R.layout.simple_dropdown_item_1line, names)
                            quickAdd.setAdapter(qAdapter)
                            if (names.isNotEmpty()) quickAdd.showDropDown()
                        }
                    }
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        quickAdd.setOnItemClickListener { parent, view1, position, id ->
            val selected = parent.getItemAtPosition(position) as? String
            AppDatabase.ioExecutor.execute {
                val gId = GullySyncManager.getCurrentGullyId(this@PlayerListActivity) ?: "local"
                val players = db?.playerDao()?.getAllPlayersByGully(gId)?.filterNotNull() ?: return@execute
                for (p in players) {
                    if (p == null) continue
                    val matchName = "${p.name} (${p.jerseyNumber})"
                    if (matchName == selected) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            nameInput.setText(p.name)
                            jerseyInput.setText(p.jerseyNumber)
                            val photoTarget = p.photoUri.takeIf { !it.isNullOrBlank() } ?: p.photoUrl
                            pendingPhotoUri = photoTarget
                            if (!photoTarget.isNullOrEmpty()) {
                                try {
                                    val cleanP = photoTarget.removePrefix("file://")
                                    val sig = if (cleanP.startsWith("/")) {
                                        val f = File(cleanP)
                                        if (f.exists()) "${f.lastModified()}_${f.length()}" else photoTarget.hashCode().toString()
                                    } else {
                                        photoTarget.hashCode().toString()
                                    }
                                    Glide.with(this@PlayerListActivity)
                                        .load(photoTarget)
                                        .signature(com.bumptech.glide.signature.ObjectKey(sig))
                                        .placeholder(android.R.drawable.ic_menu_gallery)
                                        .error(android.R.drawable.ic_menu_gallery)
                                        .into(preview)
                                } catch (e: Exception) {
                                    Log.e("PlayerList", "Failed to load photo: ${e.message}")
                                }
                            } else {
                                preview.setImageResource(android.R.drawable.ic_menu_gallery)
                            }
                            quickAdd.setText("")
                        }
                        break
                    }
                }
            }
        }

        val dialog = showDynamicDialog {
            setTitle("New Player")
            setView(view)
            setPositiveButton("Save", null)
            setNegativeButton("Cancel", null)
        }

        // Show pending photo if exists (from previous camera/gallery selection)
        if (!pendingPhotoUri.isNullOrEmpty()) {
            try {
                preview.setImageURI(Uri.parse(pendingPhotoUri))
            } catch (e: Exception) {
                Log.e("PlayerList", "Failed to load pending photo: ${e.message}")
            }
        }

        view.findViewById<View>(R.id.btnTakePhoto).setOnClickListener {
            val name = nameInput.text.toString().trim()
            val jersey = jerseyInput.text.toString().trim()
            if (name.isEmpty()) { nameInput.error = "Enter name first"; return@setOnClickListener }
            if (jersey.isEmpty()) { jerseyInput.error = "Enter jersey (1-999)"; return@setOnClickListener }
            pendingName = name
            pendingJersey = jersey
            launchCamera()
        }

        view.findViewById<View>(R.id.btnPickGallery).setOnClickListener {
            val name = nameInput.text.toString().trim()
            val jersey = jerseyInput.text.toString().trim()
            if (name.isEmpty()) { nameInput.error = "Enter name first"; return@setOnClickListener }
            if (jersey.isEmpty()) { jerseyInput.error = "Enter jersey (1-999)"; return@setOnClickListener }
            pendingName = name
            pendingJersey = jersey
            launchGallery()
        }

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { positiveBtn ->
            val name = nameInput.text.toString().trim()
            val jersey = jerseyInput.text.toString().trim()
            if (name.isNotEmpty() && jersey.isNotEmpty()) {
                positiveBtn.isEnabled = false
                checkForDuplicateAndSave(name, jersey, pendingPhotoUri, dialog)
            } else {
                if (name.isEmpty()) nameInput.error = "Required"
                if (jersey.isEmpty()) jerseyInput.error = "1-999"
            }
        }
        dialog.setOnDismissListener { 
            pendingPhotoUri = null
            currentDialogPreview = null
        }
    }

    private fun checkForDuplicateAndSave(name: String, jersey: String, photo: String?, mainDialog: AlertDialog) {
        if (!GullySyncManager.isNetworkAvailable(this)) {
            Toast.makeText(this, "Internet connection required to create a new player.", Toast.LENGTH_LONG).show()
            mainDialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
            return
        }

        val gId = GullySyncManager.getCurrentGullyId(this) ?: "local"
        AppDatabase.ioExecutor.execute {
            val db = getInstance(this)
            // Strict check for Name match in this League/Gully
            val nameMatch = db.playerDao().getPlayerByNameByGully(name, gId)

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread

                if (nameMatch != null) {
                    AlertDialog.Builder(this@PlayerListActivity)
                        .setMessage("This player already exists in some other Gully. Change your name a little bit to create a new player.")
                        .setPositiveButton("Dismiss") { d, _ -> d.dismiss() }
                        .show()
                    mainDialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
                } else {
                    GullySyncManager.checkGlobalPlayerExistsByName(this@PlayerListActivity, name, gId) { existsInOtherGully ->
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread

                            if (existsInOtherGully) {
                                AlertDialog.Builder(this@PlayerListActivity)
                                    .setMessage("This player already exists in some other Gully. Change your name a little bit to create a new player.")
                                    .setPositiveButton("Dismiss") { d, _ -> d.dismiss() }
                                    .show()
                                mainDialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
                            } else {
                                savePlayer(name, jersey, photo)
                                mainDialog.dismiss()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun importPlayer(player: PlayerEntity) {
        val gId = GullySyncManager.getCurrentGullyId(this) ?: "local"
        AppDatabase.ioExecutor.execute {
            val db = getInstance(this)
            val originalGlobalId = player.globalId ?: player.id

            // 1. GULLY-SPECIFIC LINK: Check if this player already exists IN THIS GULLY by Name
            var existingInGully = db.playerDao().getPlayerByNameByGully(player.name, gId)
            
            // 2. SEARCH BY GLOBAL ID IN THIS GULLY
            if (existingInGully == null) {
                existingInGully = db.playerDao().getAllPlayersByGully(gId)?.find { it?.globalId == originalGlobalId }
            }
            
            val targetId = existingInGully?.id ?: player.id
            val resolvedPhoto = when {
                !player.photoBase64.isNullOrEmpty() -> PhotoUtils.base64ToPath(this@PlayerListActivity, player.photoBase64, targetId)
                !player.photoUri.isNullOrEmpty() && (!player.photoUri.startsWith("/") || java.io.File(player.photoUri.removePrefix("file://")).exists()) -> player.photoUri
                !player.photoUrl.isNullOrEmpty() -> player.photoUrl
                else -> null
            }

            val finalPlayer = if (existingInGully != null) {
                // UPDATE: Keep the player in this gully, just update their global identity
                existingInGully.apply {
                    this.globalId = originalGlobalId
                    if (resolvedPhoto != null) this.photoUri = resolvedPhoto
                }
            } else {
                // NEW: Create a new local entry for this gully (Does not affect other gullies)
                player.apply {
                    this.id = java.util.UUID.randomUUID().toString() // Important: New local ID
                    this.globalId = originalGlobalId
                    this.gullyId = gId
                    this.createdAt = System.currentTimeMillis()
                    if (resolvedPhoto != null) this.photoUri = resolvedPhoto
                }
            }

            db.playerDao().insertPlayer(finalPlayer)
            if (finalPlayer.photoUri.isNotEmpty()) {
                PhotoUtils.propagatePlayerPhoto(this@PlayerListActivity, finalPlayer, finalPlayer.photoUri)
            } else {
                GullySyncManager.syncPlayerToCloud(gId, finalPlayer)
            }

            runOnUiThread {
                val msg = if (existingInGully != null) "Updated ${player.name} in this League!" else "Imported ${player.name} to this League!"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                loadLocalPlayers()
            }
        }
    }

    private fun deduplicateLocalPlayers(db: AppDatabase) {
        try {
            // Logic: Merge duplicates ONLY within the same gully to avoid "moving" players accidentally
            val allPlayers = db.playerDao().getAllPlayers()?.filterNotNull() ?: emptyList()
            
            // Group by (Gully ID + Name + Jersey)
            val groups = allPlayers.groupBy { 
                val gId = it.gullyId ?: "local"
                val pName = it.name?.lowercase()?.trim() ?: ""
                val pJersey = it.jerseyNumber?.trim() ?: "0"
                "$gId|$pName|$pJersey"
            }

            groups.forEach { (_, matches) ->
                if (matches.size > 1) {
                    // Keep the one with a photo or the oldest one
                    val target = matches.sortedWith(compareByDescending<PlayerEntity> { !it.photoUri.isNullOrEmpty() }
                        .thenBy { it.createdAt }
                    ).firstOrNull() ?: return@forEach

                    matches.forEach { duplicate ->
                        if (duplicate.id != target.id) {
                            Log.d("DEDUPLICATION", "Merging local duplicate ${duplicate.name} in ${duplicate.gullyId}")
                            db.statsDao().updatePlayerIdInStats(duplicate.id, target.id)
                            db.playerDao().deletePlayer(duplicate)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("DEDUPLICATION", "Error during deduplication: ${e.message}")
        }
    }

    private fun launchCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), PERM_CAMERA)
            return
        }

        try {
            val photoFile = createImageFile()
            currentCameraUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", photoFile)
            takePicture.launch(currentCameraUri!!)
        } catch (e: Exception) {
            Toast.makeText(this, "Camera error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchGallery() {
        pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    @Throws(IOException::class)
    private fun createImageFile(): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        return File.createTempFile("PLAYER_${stamp}_", ".jpg", dir)
    }

    private fun savePlayer(name: String, jersey: String, photoUri: String?) {
        commitPlayerToDatabase(name, jersey, photoUri)
    }

    private fun commitPlayerToDatabase(name: String, jersey: String, photoUri: String?) {
        val trimmedName = name.trim()
        val gId = GullySyncManager.getCurrentGullyId(this) ?: "local"
        AppDatabase.ioExecutor.execute {
            val db = getInstance(this)
            
            // UNIQUE IDENTITY: Check for existing player by Name in this gully
            val existing = db.playerDao().getPlayerByNameByGully(trimmedName, gId)
            
            val finalEntity = if (existing != null) {
                // If match exists, update jersey and photo if provided
                existing.apply {
                    this.jerseyNumber = jersey
                    if (!photoUri.isNullOrEmpty()) this.photoUri = photoUri
                }
            } else {
                // Create a new player
                PlayerEntity(trimmedName, jersey, photoUri).apply { this.gullyId = gId }
            }

            db.playerDao().insertPlayer(finalEntity)
            
            // CLOUD SYNC & PHOTO PROPAGATION
            if (!photoUri.isNullOrEmpty()) {
                PhotoUtils.propagatePlayerPhoto(this@PlayerListActivity, finalEntity, finalEntity.photoUri)
            } else {
                GullySyncManager.syncPlayerToCloud(gId, finalEntity)
            }

            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    loadLocalPlayers()
                    pendingPhotoUri = null
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERM_CAMERA && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            launchCamera()
        }
    }

    private inner class PlayerAdapter(private var players: MutableList<PlayerEntity?>) :
        RecyclerView.Adapter<PlayerAdapter.Holder>() {

        fun updateData(newPlayers: List<PlayerEntity?>) {
            this.players.clear()
            this.players.addAll(newPlayers)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            return Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_player_list, parent, false))
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val p = players[position] ?: return

            val pName = p.name?.takeIf { it.isNotBlank() } ?: "Unknown Player"
            val pJersey = p.jerseyNumber?.takeIf { it.isNotBlank() } ?: "0"
            holder.name.text = "$pName (#$pJersey)"
            applyPrestige(p.id, holder.name, holder.photo)

            val df = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())
            holder.joined.text = "Joined: ${df.format(Date(p.createdAt))}"

            val photoTarget: String = when {
                !p.photoUri.isNullOrEmpty() && (!p.photoUri.startsWith("/") || File(p.photoUri.removePrefix("file://")).exists()) -> p.photoUri
                !p.photoUrl.isNullOrEmpty() -> p.photoUrl
                else -> ""
            }

            val cleanPath = photoTarget.removePrefix("file://")
            val targetKey = if (cleanPath.startsWith("/")) {
                val f = File(cleanPath)
                if (f.exists()) "${cleanPath}_${f.lastModified()}" else photoTarget
            } else {
                photoTarget
            }

            val currentLoadedKey = holder.photo.tag as? String
            val isSameTarget = (currentLoadedKey == targetKey)

            if (photoTarget.isNotEmpty() && !isFinishing && !isDestroyed) {
                if (isSameTarget && holder.photo.drawable != null) {
                    // Photo is already loaded and identical; keep it with zero re-loading overhead
                } else {
                    holder.photo.tag = targetKey
                    try {
                        val model: Any = if (cleanPath.startsWith("/")) File(cleanPath) else photoTarget

                        var req = Glide.with(holder.itemView.context)
                            .load(model)
                            .diskCacheStrategy(DiskCacheStrategy.ALL)
                            .skipMemoryCache(false)
                            .error(R.drawable.ic_person_placeholder)
                            .dontAnimate()

                        if (holder.photo.drawable != null) {
                            req = req.placeholder(holder.photo.drawable)
                        }

                        req.into(holder.photo)
                    } catch (_: Exception) {
                        Glide.with(holder.itemView.context).clear(holder.photo)
                        holder.photo.setImageResource(R.drawable.ic_person_placeholder)
                    }
                }
            } else {
                holder.photo.tag = null
                Glide.with(holder.itemView.context).clear(holder.photo)
                holder.photo.setImageResource(R.drawable.ic_person_placeholder)
            }

            holder.badgeLayout.removeAllViews()
            addBadgeIfRanked(holder.badgeLayout, p.id, RankingRegistry.top3OverallIds, RankingRegistry.getPrestigeGoldColor(this@PlayerListActivity))
            addBadgeIfRanked(holder.badgeLayout, p.id, RankingRegistry.top3BattingIds, RankingRegistry.getPrestigeOrangeColor(this@PlayerListActivity))
            addBadgeIfRanked(holder.badgeLayout, p.id, RankingRegistry.top3BowlingIds, RankingRegistry.getPrestigePurpleColor(this@PlayerListActivity))

            holder.itemView.setOnClickListener {
                val intent = Intent(this@PlayerListActivity, PlayerDetailsActivity::class.java)
                intent.putExtra("playerId", p.id)
                val options = ActivityOptionsCompat.makeSceneTransitionAnimation(this@PlayerListActivity, holder.photo, "player_image_transition")
                startActivity(intent, options.toBundle())
            }
        }

        override fun getItemCount(): Int = players.size

        private fun addBadgeIfRanked(container: LinearLayout, pid: String?, top3: List<String?>, badgeColor: Int) {
            val rank = top3.indexOf(pid) + 1
            if (rank > 0) {
                val tv = TextView(container.context).apply {
                    tag = "custom_color"
                }
                val size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 24f, container.resources.displayMetrics).toInt()
                val lp = LinearLayout.LayoutParams(size, size).apply { setMargins(4, 0, 4, 0) }
                tv.layoutParams = lp
                val shape = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(badgeColor)
                }
                tv.background = shape
                tv.setTextColor(-0x1)
                tv.textSize = 12f
                tv.setTypeface(null, Typeface.BOLD)
                tv.gravity = Gravity.CENTER
                tv.text = rank.toString()
                container.addView(tv)
            }
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val photo: ShapeableImageView = v.findViewById(R.id.playerPhoto)
            val name: TextView = v.findViewById(R.id.playerName)
            val joined: TextView = v.findViewById(R.id.playerJoined)
            val badgeLayout: LinearLayout = v.findViewById(R.id.layoutRankBadges)
        }
    }

    companion object {
        private const val PERM_CAMERA = 2001
    }
}
