package com.whytube.app.ui

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.common.util.concurrent.ListenableFuture
import com.whytube.app.PlaybackService
import com.whytube.app.R
import com.whytube.app.api.VideoDetails
import com.whytube.app.api.VideoItem
import com.whytube.app.api.VideoStream
import com.whytube.app.api.YouTube
import com.whytube.app.databinding.ActivityPlayerBinding
import com.whytube.app.utils.DownloadHelper
import com.whytube.app.utils.FavoritesManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var favoritesManager: FavoritesManager
    private lateinit var relatedAdapter: VideoAdapter
    private lateinit var controllerFuture: ListenableFuture<MediaController>
    private var player: MediaController? = null
    private var currentVideo: VideoItem? = null
    private var videoDetails: VideoDetails? = null
    private var loadJob: Job? = null
    private var audioOnly = false

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            binding.playerLoading.visibility =
                if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
        }

        override fun onPlayerError(error: PlaybackException) {
            binding.playerLoading.visibility = View.GONE
            toast("Gagal memutar. Tekan tombol muat ulang.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        favoritesManager = FavoritesManager(this)

        @Suppress("DEPRECATION")
        currentVideo = intent.getSerializableExtra("VIDEO_ITEM") as? VideoItem
        if (currentVideo == null) { finish(); return }

        setupInitialUi()
        setupRelatedList()
        setupButtons()

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture.addListener({
            if (!isDestroyed && !controllerFuture.isCancelled) {
                player = controllerFuture.get().also {
                    it.addListener(listener)
                    binding.playerView.player = it
                }
                videoDisabled(false)
                load()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun load() {
        val id = currentVideo?.id ?: return
        loadJob?.cancel()
        videoDetails = null
        player?.stop()
        binding.playerLoading.visibility = View.VISIBLE
        loadJob = lifecycleScope.launch {
            YouTube.details(id).onSuccess { d ->
                videoDetails = d
                binding.tvPlayerTitle.text = d.title
                binding.tvPlayerStats.text = "${d.viewsFormatted} • ${d.publishedTime}"
                binding.tvPlayerChannelName.text = d.uploaderName
                binding.tvDescription.text = d.description.ifEmpty { "Tidak ada deskripsi." }
                relatedAdapter.submitList(d.relatedVideos)
                val stream = pick()
                if (stream == null) toast("Stream tidak tersedia") else play(stream, 0L)
            }.onFailure {
                binding.playerLoading.visibility = View.GONE
                toast("Gagal mengambil video: ${it.message}")
            }
        }
    }

    private fun pick(): VideoStream? {
        val streams = videoDetails?.streams ?: return null
        if (audioOnly) return streams.lastOrNull { it.isAudioOnly }
        val saved = getSharedPreferences("whytube_prefs", Context.MODE_PRIVATE)
            .getString("default_quality", "360p")
        return streams.find { it.quality == saved }
            ?: streams.firstOrNull { !it.isAudioOnly }
            ?: streams.firstOrNull()
    }

    private fun play(stream: VideoStream, position: Long) {
        val p = player ?: return
        val d = videoDetails ?: return
        val uri = Uri.parse(stream.url)
        val item = MediaItem.Builder()
            .setMediaId(d.id)
            .setUri(uri)
            .setMimeType(if (stream.quality == "Live") stream.mimeType else null)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(MediaMetadata.Builder()
                .setTitle(d.title).setArtist(d.uploaderName)
                .setArtworkUri(Uri.parse("https://i.ytimg.com/vi/${d.id}/hqdefault.jpg"))
                .build())
            .build()
        binding.btnQuality.text = stream.quality
        p.setMediaItem(item, position)
        p.prepare()
        p.play()
    }

    private fun setupInitialUi() {
        val video = currentVideo ?: return
        binding.tvPlayerTitle.text = video.title
        binding.tvPlayerStats.text = "${video.uploaderName} • ${video.viewsFormatted}"
        binding.tvPlayerChannelName.text = video.uploaderName
        updateBookmarkIcon(favoritesManager.isFavorite(video.id))
    }

    private fun setupRelatedList() {
        relatedAdapter = VideoAdapter(onVideoClick = {
            currentVideo = it
            setupInitialUi()
            load()
        })
        binding.rvRelatedVideos.layoutManager = LinearLayoutManager(this)
        binding.rvRelatedVideos.adapter = relatedAdapter
    }

    private fun setupButtons() {
        binding.btnToggleAudioMode.setOnClickListener {
            if (videoDetails == null) return@setOnClickListener
            if (videoDetails?.streams?.none { it.isAudioOnly } == true) {
                toast("Audio saja tidak tersedia")
                return@setOnClickListener
            }
            audioOnly = !audioOnly
            binding.layoutAudioOnly.visibility = if (audioOnly) View.VISIBLE else View.GONE
            binding.btnToggleAudioMode.text = if (audioOnly) "Mode Video" else "Mode Audio"
            pick()?.let { s -> play(s, player?.currentPosition ?: 0L) }
        }
        binding.btnQuality.setOnClickListener {
            choose("Pilih Kualitas") { s ->
                audioOnly = s.isAudioOnly
                binding.layoutAudioOnly.visibility = if (audioOnly) View.VISIBLE else View.GONE
                if (!audioOnly) getSharedPreferences("whytube_prefs", Context.MODE_PRIVATE)
                    .edit().putString("default_quality", s.quality).apply()
                play(s, player?.currentPosition ?: 0L)
            }
        }
        binding.btnDownload.setOnClickListener {
            val title = videoDetails?.title ?: return@setOnClickListener
            val izin = android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            if (Build.VERSION.SDK_INT in 23..28 &&
                checkSelfPermission(izin) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(izin), 1)
                toast("Izinkan penyimpanan, lalu tekan Unduh lagi")
                return@setOnClickListener
            }
            choose("Unduh") { s -> DownloadHelper.downloadMedia(this, title, s.url, s.isAudioOnly) }
        }
        binding.btnSpeed.setOnClickListener {
            val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
            AlertDialog.Builder(this).setTitle("Kecepatan")
                .setItems(speeds.map { "${it}x" }.toTypedArray()) { _, i ->
                    player?.setPlaybackSpeed(speeds[i])
                    binding.btnSpeed.text = "${speeds[i]}x"
                }.show()
        }
        binding.btnTimer.setOnClickListener {
            val minutes = intArrayOf(0, 15, 30, 45, 60)
            AlertDialog.Builder(this).setTitle("Sleep Timer")
                .setItems(minutes.map { if (it == 0) "Matikan" else "$it Menit" }.toTypedArray()) { _, i ->
                    PlaybackService.setSleep(minutes[i])
                    binding.btnTimer.text = if (minutes[i] == 0) "Timer" else "${minutes[i]}m"
                }.show()
        }
        binding.btnPlayerBookmark.setOnClickListener {
            currentVideo?.let { updateBookmarkIcon(favoritesManager.toggleFavorite(it)) }
        }
        binding.btnPiP.setOnClickListener { enterPipMode() }
        binding.btnWebMode.setOnClickListener { load() }
    }

    private fun choose(title: String, action: (VideoStream) -> Unit) {
        val streams = videoDetails?.streams?.takeIf { it.isNotEmpty() } ?: return
        AlertDialog.Builder(this).setTitle(title)
            .setItems(streams.map { it.quality }.toTypedArray()) { _, i -> action(streams[i]) }
            .show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun updateBookmarkIcon(isFav: Boolean) {
        binding.btnPlayerBookmark.setImageResource(
            if (isFav) R.drawable.ic_bookmark else R.drawable.ic_bookmark_border
        )
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            } catch (e: Exception) {
                Toast.makeText(this, "Gagal masuk mode PiP: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "Fitur PiP membutuhkan Android 8.0 ke atas", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            binding.scrollDetails.visibility = View.GONE
            binding.playerView.useController = false
            binding.playerContainer.layoutParams.height = ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            binding.scrollDetails.visibility = View.VISIBLE
            binding.playerView.useController = true
            val density = resources.displayMetrics.density
            binding.playerContainer.layoutParams.height = (220 * density).toInt()
        }
    }

    // Layar mati / pindah aplikasi: gambar dimatikan, suara jalan terus
    private fun videoDisabled(off: Boolean) {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, off).build()
    }

    override fun onStart() {
        super.onStart()
        videoDisabled(false)
    }

    override fun onStop() {
        videoDisabled(true)
        super.onStop()
    }

    override fun onDestroy() {
        player?.removeListener(listener)
        binding.playerView.player = null
        if (::controllerFuture.isInitialized) MediaController.releaseFuture(controllerFuture)
        super.onDestroy()
    }
}
