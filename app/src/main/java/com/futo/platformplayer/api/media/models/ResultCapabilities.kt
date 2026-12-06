package com.futo.platformplayer.api.media.models

import android.content.Context
import com.caoccao.javet.values.V8Value
import com.caoccao.javet.values.primitive.V8ValueInteger
import com.caoccao.javet.values.reference.V8ValueArray
import com.caoccao.javet.values.reference.V8ValueObject
import com.futo.platformplayer.R
import com.futo.platformplayer.engine.IV8PluginConfig
import com.futo.platformplayer.ensureIsBusy
import com.futo.platformplayer.expectV8Variant
import com.futo.platformplayer.getOrDefault
import com.futo.platformplayer.getOrThrow


class ResultCapabilities(
    val types: List<String> = listOf(),
    val sorts: List<String> = listOf(),
    val filters: List<FilterGroup> = listOf()
) {

    fun hasType(type: String): Boolean {
        return types.contains(type);
    }
    fun hasSort(sort: String): Boolean {
        return sorts.contains(sort);
    }

    companion object {
        const val TYPE_VIDEOS = "VIDEOS";
        const val TYPE_STREAMS = "STREAMS";
        const val TYPE_LIVE = "LIVE";
        const val TYPE_POSTS = "POSTS";
        const val TYPE_MIXED = "MIXED";
        const val TYPE_SUBSCRIPTIONS = "SUBSCRIPTIONS";
        const val TYPE_SHORTS = "SHORTS";

        const val ORDER_CHONOLOGICAL = "CHRONOLOGICAL";

        const val DATE_LAST_HOUR = "LAST_HOUR";
        const val DATE_TODAY = "TODAY";
        const val DATE_LAST_WEEK = "LAST_WEEK";
        const val DATE_LAST_MONTH = "LAST_MONTH";
        const val DATE_LAST_YEAR = "LAST_YEAR";

        const val DURATION_SHORT = "SHORT";
        const val DURATION_MEDIUM = "MEDIUM";
        const val DURATION_LONG = "LONG";

        fun localizeSort(context: Context, sort: String): String {
            return when (sort.trim().uppercase()) {
                "DEFAULT" -> context.getString(R.string.sort_default)
                ORDER_CHONOLOGICAL, "NEWEST", "DATE", "UPLOAD DATE" -> context.getString(R.string.sort_chronological)
                "VIEWS", "MOST VIEWS", "MOST VIEWED" -> context.getString(R.string.sort_views)
                "RATING", "HIGHEST RATING", "TOP RATED" -> context.getString(R.string.sort_rating)
                "RELEVANCE" -> context.getString(R.string.sort_relevance)
                "POPULAR", "MOST POPULAR" -> context.getString(R.string.sort_popular)
                "OLDEST" -> context.getString(R.string.sort_oldest)
                else -> sort
            }
        }

        fun localizeFilterGroup(context: Context, group: FilterGroup): String {
            return when (group.idOrName.trim().lowercase()) {
                "date", "upload date" -> context.getString(R.string.filter_group_upload_date)
                "duration" -> context.getString(R.string.filter_group_duration)
                "features" -> context.getString(R.string.filter_group_features)
                "type" -> context.getString(R.string.filter_group_type)
                else -> when (group.name.trim().lowercase()) {
                    "date", "upload date" -> context.getString(R.string.filter_group_upload_date)
                    "duration" -> context.getString(R.string.filter_group_duration)
                    "features" -> context.getString(R.string.filter_group_features)
                    "type" -> context.getString(R.string.filter_group_type)
                    else -> group.name
                }
            }
        }

        fun localizeFilterOption(context: Context, option: FilterCapability): String {
            val key = option.idOrName.trim().uppercase()
            return when (key) {
                DATE_LAST_HOUR, "LAST HOUR" -> context.getString(R.string.filter_last_hour)
                DATE_TODAY, "THIS DAY" -> context.getString(R.string.filter_today)
                DATE_LAST_WEEK, "THIS WEEK", "LAST WEEK" -> context.getString(R.string.filter_this_week)
                DATE_LAST_MONTH, "THIS MONTH", "LAST MONTH" -> context.getString(R.string.filter_this_month)
                DATE_LAST_YEAR, "THIS YEAR", "LAST YEAR" -> context.getString(R.string.filter_this_year)
                DURATION_SHORT, "UNDER 4 MINUTES" -> context.getString(R.string.filter_duration_short)
                DURATION_MEDIUM, "4-20 MINUTES" -> context.getString(R.string.filter_duration_medium)
                DURATION_LONG, "OVER 20 MINUTES" -> context.getString(R.string.filter_duration_long)
                "SUBTITLES", "SUBTITLES/CC" -> context.getString(R.string.filter_feature_subtitles)
                "LIVE" -> context.getString(R.string.filter_feature_live)
                "CREATIVE COMMONS" -> context.getString(R.string.filter_feature_cc)
                else -> when (option.name.trim().uppercase()) {
                    "LAST HOUR" -> context.getString(R.string.filter_last_hour)
                    "TODAY", "THIS DAY" -> context.getString(R.string.filter_today)
                    "THIS WEEK", "LAST WEEK" -> context.getString(R.string.filter_this_week)
                    "THIS MONTH", "LAST MONTH" -> context.getString(R.string.filter_this_month)
                    "THIS YEAR", "LAST YEAR" -> context.getString(R.string.filter_this_year)
                    "UNDER 4 MINUTES", "SHORT" -> context.getString(R.string.filter_duration_short)
                    "4-20 MINUTES", "MEDIUM" -> context.getString(R.string.filter_duration_medium)
                    "OVER 20 MINUTES", "LONG" -> context.getString(R.string.filter_duration_long)
                    "SUBTITLES", "SUBTITLES/CC" -> context.getString(R.string.filter_feature_subtitles)
                    "LIVE" -> context.getString(R.string.filter_feature_live)
                    "CREATIVE COMMONS" -> context.getString(R.string.filter_feature_cc)
                    else -> option.name
                }
            }
        }

        fun fromV8(config: IV8PluginConfig, value: V8ValueObject): ResultCapabilities {
            val contextName = "ResultCapabilities";
            value.ensureIsBusy();
            return ResultCapabilities(
                value.getOrThrow<V8ValueArray>(config, "types", contextName).toArray().map { it.expectV8Variant(config, "Capabilities.types") },
                value.getOrThrow<V8ValueArray>(config, "sorts", contextName).toArray().map { it.expectV8Variant(config, "Capabilities.sorts"); },
                value.getOrDefault<V8ValueArray>(config, "filters", contextName, null)
                    ?.toArray()
                    ?.map { FilterGroup.fromV8(config, it as V8ValueObject) }
                    ?.toList() ?: listOf());
        }
    }
}


@kotlinx.serialization.Serializable
class FilterGroup(
    val name: String,
    val filters: List<FilterCapability> = listOf(),
    val isMultiSelect: Boolean,
    val id: String? = null
) {
    val idOrName: String get() = id ?: name;

    companion object {
        fun fromV8(config: IV8PluginConfig, value: V8ValueObject): FilterGroup {
            value.ensureIsBusy();
            return FilterGroup(
                value.getString("name"),
                value.getOrDefault<V8ValueArray>(config, "filters", "FilterGroup", null)
                    ?.toArray()
                    ?.map { FilterCapability.fromV8(it as V8ValueObject) }
                    ?.toList() ?: listOf(),
                value.getBoolean("isMultiSelect"),
                value.getString("id"));
        }
    }
}

@kotlinx.serialization.Serializable
class FilterCapability(
    val name: String,
    val value: String,
    val id: String? = null) {
    val idOrName: String get() = id ?: name;

    companion object {
        fun fromV8(obj: V8ValueObject): FilterCapability {
            obj.ensureIsBusy();
            val value = obj.get("value") as V8Value;
            return FilterCapability(
                obj.getString("name"),
                if(value is V8ValueInteger)
                    value.value.toString()
                else
                    value.toString(),
                obj.getString("id")
            );
        }
    }
}