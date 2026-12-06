package com.futo.platformplayer.views.overlays

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.futo.platformplayer.R
import com.futo.platformplayer.api.media.YouTubeTitleResolver
import com.futo.platformplayer.api.media.models.video.IPlatformVideo
import com.futo.platformplayer.constructs.Event0
import com.futo.platformplayer.constructs.Event1
import com.futo.platformplayer.toHumanNumber
import com.futo.platformplayer.toHumanTime
import com.futo.platformplayer.views.others.CreatorThumbnail
import com.futo.platformplayer.views.subscriptions.SubscribeButton

class FullscreenMoreVideosOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    val onClose = Event0()
    val onVideoSelected = Event1<IPlatformVideo>()
    val onChannelClicked = Event0()

    private val _textTitle: TextView
    private val _buttonClose: ImageButton
    private val _cardChannel: View
    private val _creatorThumbnail: CreatorThumbnail
    private val _textChannelName: TextView
    private val _textChannelSubs: TextView
    private val _buttonSubscribe: SubscribeButton
    private val _recycler: RecyclerView
    private val _textEmpty: TextView
    private val _adapter: RecommendedAdapter

    init {
        LayoutInflater.from(context).inflate(R.layout.overlay_fullscreen_more_videos, this, true)
        _textTitle = findViewById(R.id.text_fs_title)
        _buttonClose = findViewById(R.id.button_fs_close)
        _cardChannel = findViewById(R.id.card_fs_channel)
        _creatorThumbnail = findViewById(R.id.fs_creator_thumbnail)
        _textChannelName = findViewById(R.id.text_fs_channel_name)
        _textChannelSubs = findViewById(R.id.text_fs_channel_subs)
        _buttonSubscribe = findViewById(R.id.fs_button_subscribe)
        _recycler = findViewById(R.id.recycler_fs_recommended)
        _textEmpty = findViewById(R.id.text_fs_empty)

        _adapter = RecommendedAdapter { video ->
            hide()
            onVideoSelected.emit(video)
        }
        _recycler.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        _recycler.adapter = _adapter

        _buttonClose.setOnClickListener {
            hide()
            onClose.emit()
        }
        findViewById<View>(R.id.fullscreen_more_root).setOnClickListener {
            hide()
            onClose.emit()
        }
        _cardChannel.setOnClickListener {
            hide()
            onChannelClicked.emit()
        }
    }

    fun bindVideo(
        title: String,
        channelName: String,
        channelUrl: String?,
        channelThumbnail: String?,
        subscribers: Long?
    ) {
        _textTitle.text = title
        _textChannelName.text = channelName
        if (subscribers != null && subscribers > 0L) {
            _textChannelSubs.text = "${subscribers.toHumanNumber()} ${context.getString(R.string.subscribers)}"
            _textChannelSubs.visibility = View.VISIBLE
        } else {
            _textChannelSubs.visibility = View.GONE
        }
        _creatorThumbnail.setThumbnail(channelThumbnail, false)
        if (!channelUrl.isNullOrBlank()) {
            _buttonSubscribe.visibility = View.VISIBLE
            _buttonSubscribe.setSubscribeChannel(channelUrl)
        } else {
            _buttonSubscribe.visibility = View.GONE
        }
    }

    fun setRecommendations(videos: List<IPlatformVideo>?) {
        val list = videos ?: emptyList()
        _adapter.submit(list)
        _textEmpty.isVisible = list.isEmpty()
        _recycler.isVisible = list.isNotEmpty()
        _recycler.requestLayout()
    }

    fun show() {
        visibility = View.VISIBLE
        alpha = 0f
        requestLayout()
        _recycler.requestLayout()
        animate().alpha(1f).setDuration(150).start()
    }

    fun hide() {
        if (visibility != View.VISIBLE) return
        animate().alpha(0f).setDuration(120).withEndAction {
            visibility = View.GONE
            alpha = 1f
        }.start()
    }

    private class RecommendedAdapter(
        private val onClick: (IPlatformVideo) -> Unit
    ) : RecyclerView.Adapter<RecommendedViewHolder>() {
        private var items: List<IPlatformVideo> = emptyList()

        fun submit(newItems: List<IPlatformVideo>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecommendedViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_fullscreen_recommended_video, parent, false)
            return RecommendedViewHolder(view, onClick)
        }

        override fun onBindViewHolder(holder: RecommendedViewHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size
    }

    private class RecommendedViewHolder(
        itemView: View,
        private val onClick: (IPlatformVideo) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val thumb: ImageView = itemView.findViewById(R.id.image_thumbnail)
        private val duration: TextView = itemView.findViewById(R.id.text_duration)
        private val title: TextView = itemView.findViewById(R.id.text_title)
        private val author: TextView = itemView.findViewById(R.id.text_author)

        fun bind(video: IPlatformVideo) {
            val thumbUrl = video.thumbnails.getHQThumbnail() ?: video.thumbnails.getLQThumbnail()
            Glide.with(itemView.context)
                .load(thumbUrl)
                .centerCrop()
                .into(thumb)

            if (video.isLive) {
                duration.text = itemView.context.getString(R.string.live)
                duration.visibility = View.VISIBLE
            } else if (video.duration > 0) {
                duration.text = video.duration.toHumanTime(false)
                duration.visibility = View.VISIBLE
            } else {
                duration.visibility = View.GONE
            }

            val displayTitle = YouTubeTitleResolver.getCachedOrOriginal(video.url, video.id.value, video.name)
            title.tag = video.url
            title.text = displayTitle
            YouTubeTitleResolver.resolveAsync(video.url, video.id.value, displayTitle) { resolved ->
                if (title.tag == video.url) title.text = resolved
            }

            val displayAuthor = YouTubeTitleResolver.getCachedChannelNameOrOriginal(video.author.url, video.author.name)
            author.tag = video.author.url
            author.text = displayAuthor
            YouTubeTitleResolver.resolveChannelNameAsync(video.author.url, displayAuthor) { resolved ->
                if (author.tag == video.author.url) author.text = resolved
            }

            itemView.setOnClickListener { onClick(video) }
        }
    }
}
