package com.discord.widgets.applicationdirectory

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.discord.R
import com.discord.api.applicationdirectory.ApplicationDirectoryApplication
import com.discord.api.applicationdirectory.ApplicationDirectoryCategory
import com.discord.app.AppFragment
import com.discord.app.AppScreenRouter
import com.discord.app.AppViewModel
import com.discord.app.appViewModels
import com.discord.databinding.WidgetApplicationDirectoryBinding
import com.discord.databinding.WidgetApplicationDirectoryItemBinding
import com.discord.stores.StoreApplicationDirectory
import com.discord.stores.StoreStream
import com.discord.utilities.icon.IconUtils
import com.discord.utilities.images.MGImages
import com.discord.utilities.rx.appSubscribe
import com.discord.utilities.rx.ui
import java.text.NumberFormat
import java.util.concurrent.TimeUnit
import rx.Scheduler
import rx.schedulers.Schedulers
import rx.subjects.PublishSubject

class WidgetApplicationDirectory : AppFragment(R.layout.widget_application_directory) {
    private var binding: WidgetApplicationDirectoryBinding? = null
    private val viewModel: ApplicationDirectoryViewModel by appViewModels { ApplicationDirectoryViewModel() }
    private val adapter = ApplicationAdapter { WidgetApplicationDirectoryDetail.launch(requireContext(), it.id) }
    private val embedded: Boolean get() = arguments?.getBoolean(ARG_EMBEDDED) == true
    private var renderedCategories: List<ApplicationDirectoryCategory>? = null
    private var query = ""
    private var selectedCategoryId: Int? = null

    override fun onViewBound(view: View) {
        super.onViewBound(view)
        val binding = WidgetApplicationDirectoryBinding.bind(view).also { this.binding = it }
        // Inside Discover's Apps tab the host's toolbar already says where you are.
        binding.appBar.visibility = if (embedded) View.GONE else View.VISIBLE
        binding.toolbar.setNavigationOnClickListener { activity?.onBackPressed() }
        binding.applications.adapter = adapter
        binding.applications.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0) return
                    val layout = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    if (layout.findLastVisibleItemPosition() >= adapter.itemCount - LOAD_MORE_THRESHOLD) {
                        viewModel.loadMore()
                    }
                }
            },
        )
        binding.message.setOnClickListener { viewModel.retry() }
        binding.search.bindTextWatcher(this) { text ->
            if (text == query) return@bindTextWatcher
            query = text
            viewModel.search(text, selectedCategoryId)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (embedded) {
            // Every AppFragment root pads itself for the status bar and takes the theme's wallpaper;
            // nested under Discover, which already does both, that was a second band of each.
            view.fitsSystemWindows = false
            view.setPadding(0, 0, 0, 0)
            view.background = null
        }
        savedInstanceState ?: return
        selectedCategoryId = savedInstanceState.getInt(STATE_CATEGORY_ID).takeUnless { it == NO_CATEGORY }
        savedInstanceState.getString(STATE_QUERY).orEmpty().takeIf(String::isNotEmpty)?.let {
            query = it
            binding?.search?.setText(it)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_QUERY, query)
        outState.putInt(STATE_CATEGORY_ID, selectedCategoryId ?: NO_CATEGORY)
        super.onSaveInstanceState(outState)
    }

    override fun onViewBoundOrOnResume() {
        super.onViewBoundOrOnResume()
        viewModel.observeViewState().ui(this).appSubscribe(javaClass) { render(it) }
    }

    override fun onDestroyView() {
        binding?.applications?.adapter = null
        binding = null
        renderedCategories = null
        super.onDestroyView()
    }

    private fun render(state: StoreApplicationDirectory.State) {
        val binding = binding ?: return
        val search = state.search
        selectedCategoryId = search.categoryId
        renderCategories(binding, state.categories, search.categoryId)
        adapter.submit(search.applications)
        binding.progress.visibility = if (search.loading && search.applications.isEmpty()) View.VISIBLE else View.GONE
        val failed = search.error && search.applications.isEmpty()
        binding.message.visibility = if (failed || search.empty) View.VISIBLE else View.GONE
        binding.message.setText(if (failed) R.string.application_directory_error else R.string.application_directory_empty)
        binding.message.isClickable = failed
        binding.message.isFocusable = failed
    }

    /** Featured, then the server's categories, as pills like the Servers tab's. */
    private fun renderCategories(
        binding: WidgetApplicationDirectoryBinding,
        categories: List<ApplicationDirectoryCategory>,
        selected: Int?,
    ) {
        val row = binding.categories
        if (renderedCategories != categories) {
            renderedCategories = categories
            row.removeAllViews()
            val featured = categories.firstOrNull { it.id == StoreApplicationDirectory.FEATURED_CATEGORY_ID }
            addCategoryPill(row, featured?.name ?: getString(R.string.application_directory_all_categories), null)
            categories.filter { it.id != StoreApplicationDirectory.FEATURED_CATEGORY_ID }
                .forEach { addCategoryPill(row, it.name, it.id) }
        }
        for (index in 0 until row.childCount) {
            val pill = row.getChildAt(index)
            pill.isSelected = pill.tag as Int? == selected
        }
    }

    private fun addCategoryPill(row: LinearLayout, label: String, categoryId: Int?) {
        val pill = layoutInflater.inflate(R.layout.guild_discovery_tab, row, false) as TextView
        pill.text = label
        pill.tag = categoryId
        pill.setOnClickListener {
            if (categoryId == selectedCategoryId) return@setOnClickListener
            selectedCategoryId = categoryId
            binding?.applications?.scrollToPosition(0)
            viewModel.selectCategory(query, categoryId)
        }
        row.addView(pill)
    }

    companion object {
        private const val STATE_QUERY = "application_directory_query"
        private const val STATE_CATEGORY_ID = "application_directory_category_id"
        private const val NO_CATEGORY = Int.MIN_VALUE
        private const val LOAD_MORE_THRESHOLD = 5
        private const val ARG_EMBEDDED = "application_directory_embedded"

        /** The directory without its own toolbar, for Discover's Apps tab. */
        fun embedded() = WidgetApplicationDirectory().apply {
            arguments = Bundle().apply { putBoolean(ARG_EMBEDDED, true) }
        }

        fun launch(context: Context) = AppScreenRouter.launch(context, WidgetApplicationDirectory::class.java)
    }
}

class ApplicationDirectoryViewModel(
    private val store: StoreApplicationDirectory = StoreStream.getApplicationDirectory(),
    debounceScheduler: Scheduler = Schedulers.computation(),
) : AppViewModel<StoreApplicationDirectory.State>(store.getState()) {
    private val searchDebouncer = ApplicationDirectorySearchDebouncer(debounceScheduler, store::search)

    init {
        store.observeState().ui(this).subscribe(::updateViewState)
        store.loadCategories()
        store.search("")
    }

    fun search(query: String, categoryId: Int?) = searchDebouncer.submit(query, categoryId)

    /** A pill tap is deliberate: no debounce. */
    fun selectCategory(query: String, categoryId: Int?) = store.search(query, categoryId)
    fun loadMore() = store.loadNextPage()
    fun retry() = withViewState {
        store.loadCategories()
        store.search(it.search.query, it.search.categoryId)
    }

    override fun onCleared() {
        searchDebouncer.clear()
        super.onCleared()
    }
}

internal class ApplicationDirectorySearchDebouncer(
    scheduler: Scheduler,
    search: (String, Int?) -> Unit,
) {
    private data class Query(val text: String, val categoryId: Int?)
    private val queries = PublishSubject.create<Query>()
    private val subscription = queries.debounce(300, TimeUnit.MILLISECONDS, scheduler)
        .distinctUntilChanged()
        .subscribe { search(it.text, it.categoryId) }

    fun submit(query: String, categoryId: Int?) = queries.onNext(Query(query, categoryId))
    fun clear() = subscription.unsubscribe()
}

private class ApplicationAdapter(
    private val onClick: (ApplicationDirectoryApplication) -> Unit,
) : RecyclerView.Adapter<ApplicationAdapter.Holder>() {
    private var items = emptyList<ApplicationDirectoryApplication>()

    fun submit(value: List<ApplicationDirectoryApplication>) {
        if (items == value) return
        items = value
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        WidgetApplicationDirectoryItemBinding.inflate(LayoutInflater.from(parent.context), parent, false),
        onClick,
    )

    override fun getItemCount() = items.size
    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

    class Holder(
        private val binding: WidgetApplicationDirectoryItemBinding,
        private val onClick: (ApplicationDirectoryApplication) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(application: ApplicationDirectoryApplication) {
            binding.name.text = application.name
            binding.description.text = application.directoryEntry?.shortDescription
                ?.takeIf(String::isNotBlank) ?: application.description
            val installs = application.approximateUserInstallCount ?: application.approximateGuildCount
            val metadata = listOfNotNull(
                application.categories?.firstOrNull()?.name,
                installs?.let {
                    binding.root.context.getString(
                        R.string.application_directory_installs,
                        NumberFormat.getIntegerInstance().format(it),
                    )
                },
            ).joinToString(" \u00B7 ")
            binding.metadata.text = metadata
            binding.metadata.visibility = if (metadata.isEmpty()) View.GONE else View.VISIBLE
            MGImages.setImage(
                binding.icon,
                application.icon?.let { IconUtils.getApplicationIcon(application.id, it) },
            )
            binding.root.contentDescription = application.name
            binding.root.setOnClickListener { onClick(application) }
        }
    }
}
