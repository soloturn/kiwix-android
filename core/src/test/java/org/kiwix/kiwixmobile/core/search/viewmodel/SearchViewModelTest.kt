/*
 * Kiwix Android
 * Copyright (c) 2020 Kiwix <android.kiwix.org>
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.kiwix.kiwixmobile.core.search.viewmodel

import android.os.Bundle
import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import io.mockk.Runs
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.kiwix.kiwixmobile.core.R
import org.kiwix.kiwixmobile.core.R.string
import org.kiwix.kiwixmobile.core.base.SideEffect
import org.kiwix.kiwixmobile.core.dao.RecentSearchRoomDao
import org.kiwix.kiwixmobile.core.main.reader.helper.ZimFileManager
import org.kiwix.kiwixmobile.core.reader.ZimFileReader
import org.kiwix.kiwixmobile.core.reader.ZimReaderContainer
import org.kiwix.kiwixmobile.core.search.SearchListItem.RecentSearchListItem
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.ActivityResultReceived
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.ConfirmedDelete
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.CreatedWithArguments
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.ExitedSearch
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.Filter
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.OnItemClick
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.OnItemLongClick
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.OnOpenInNewTabClick
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.ReceivedPromptForSpeechInput
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.ScreenWasStartedFrom
import org.kiwix.kiwixmobile.core.search.viewmodel.Action.StartSpeechInputFailed
import org.kiwix.kiwixmobile.core.search.viewmodel.SearchOrigin.FromWebView
import org.kiwix.kiwixmobile.core.search.viewmodel.effects.DeleteRecentSearch
import org.kiwix.kiwixmobile.core.search.viewmodel.effects.OpenSearchItem
import org.kiwix.kiwixmobile.core.search.viewmodel.effects.PopBackstack
import org.kiwix.kiwixmobile.core.search.viewmodel.effects.ProcessActivityResult
import org.kiwix.kiwixmobile.core.search.viewmodel.effects.SaveSearchToRecents
import org.kiwix.kiwixmobile.core.search.viewmodel.effects.SearchArgumentProcessing
import org.kiwix.kiwixmobile.core.search.viewmodel.effects.ShowDeleteSearchDialog
import org.kiwix.kiwixmobile.core.search.viewmodel.effects.ShowToast
import org.kiwix.kiwixmobile.core.search.viewmodel.effects.StartSpeechInput
import org.kiwix.kiwixmobile.core.utils.datastore.KiwixDataStore
import org.kiwix.kiwixmobile.core.utils.dialog.AlertDialogShower
import org.kiwix.kiwixmobile.core.utils.effects.CloseKeyboard
import org.kiwix.sharedFunctions.MainDispatcherRule

@OptIn(ExperimentalCoroutinesApi::class)
internal class SearchViewModelTest {
  @RegisterExtension
  @JvmField
  val mainDispatcherRule = MainDispatcherRule()

  private val recentSearchRoomDao: RecentSearchRoomDao = mockk()
  private val zimReaderContainer: ZimReaderContainer = mockk()
  private val searchResultGenerator: SearchResultGenerator = mockk()
  private val zimFileManager: ZimFileManager = mockk()
  private val showSearchSuggestionsSpellChecked = false
  private val globalSearchResultGenerator: GlobalSearchResultGenerator = mockk()
  private val kiwixDataStore: KiwixDataStore = mockk()
  private val zimFileReader: ZimFileReader = mockk()
  private val dialogShower = mockk<AlertDialogShower>(relaxed = true)
  private val searchMutex: Mutex = Mutex()

  lateinit var viewModel: SearchViewModel

  private lateinit var recentsFromDb: MutableSharedFlow<List<RecentSearchListItem>>

  @BeforeEach
  fun init() {
    clearAllMocks()
    recentsFromDb = MutableSharedFlow(replay = 1)
    every { zimReaderContainer.withReaderBlocking<Any?>(any()) } answers {
      firstArg<(ZimFileReader) -> Any?>().invoke(zimFileReader)
    }
    every {
      zimFileReader.getSuggestedSpelledWords(any(), any())
    } returns emptyList()
    coEvery {
      searchResultGenerator.generateSearchResults(any(), any(), zimReaderContainer)
    } returns null
    coEvery {
      globalSearchResultGenerator.generateSearchResults(any(), any(), any())
    } returns emptyList()
    every { kiwixDataStore.searchMode } returns flowOf(SearchMode.TITLE.name)
    coEvery { kiwixDataStore.setSearchMode(any()) } just Runs
    every { zimReaderContainer.id } returns "id"
    every { recentSearchRoomDao.recentSearches("id") } returns recentsFromDb
    coEvery { zimFileManager.restoreLastOpenedZimFileIfNeeded(any()) } returns null
    viewModel = newSearchViewModel()
    // Mirrors what SearchScreen does as soon as it enters composition.
    viewModel.reopenLastZimFileIfNeeded()
  }

  private fun newSearchViewModel(
    showSearchSuggestionsSpellChecked: Boolean = this.showSearchSuggestionsSpellChecked
  ) = SearchViewModel(
    recentSearchRoomDao,
    zimReaderContainer,
    searchResultGenerator,
    zimFileManager,
    showSearchSuggestionsSpellChecked,
    globalSearchResultGenerator,
    kiwixDataStore,
    searchMutex,
    mainDispatcherRule.dispatcher
  ).apply {
    setAlertDialogShower(dialogShower)
  }

  @Nested
  inner class DebouncedTest {
    @Test
    fun searchState_whenDebounced_returnsLatestQuery() = runTest {
      val searchTerm1 = "query1"
      val searchTerm2 = "query2"
      val searchTerm3 = "query3"
      val suggestionSearch: SuggestionSearchWrapper = mockk()

      viewModel.uiState.test {
        skipItems(1)
        searchResult(searchTerm1, suggestionSearch, testScheduler, DEBOUNCE_DELAY / 3)
        searchResult(searchTerm2, suggestionSearch, testScheduler, DEBOUNCE_DELAY / 3)
        searchResult(searchTerm3, suggestionSearch, testScheduler, DEBOUNCE_DELAY)

        advanceUntilIdle()

        val result = expectMostRecentItem()
        assertThat(result.searchState.searchTerm).isEqualTo(searchTerm3)
        cancelAndIgnoreRemainingEvents()
      }
    }

    @Test
    fun searchState_whenUserIsTypingAndDebouncedIsNotComplete_returnsInitialState() = runTest {
      val searchTerm1 = "query1"
      val searchTerm2 = "query2"
      val searchTerm3 = "query3"
      val suggestionSearch: SuggestionSearchWrapper = mockk()

      viewModel.uiState.test {
        skipItems(1)
        searchResult(searchTerm1, suggestionSearch, testScheduler, DEBOUNCE_DELAY / 3)
        searchResult(searchTerm2, suggestionSearch, testScheduler, DEBOUNCE_DELAY / 3)
        searchResult(searchTerm3, suggestionSearch, testScheduler, DEBOUNCE_DELAY / 3)

        val latest = expectMostRecentItem()
        assertThat(latest.searchText).isEqualTo(searchTerm3)
        assertThat(latest.searchState.searchTerm).isEqualTo("")

        cancelAndIgnoreRemainingEvents()
      }
    }

    private fun searchResult(
      searchTerm: String,
      suggestionSearch: SuggestionSearchWrapper,
      testScheduler: TestCoroutineScheduler,
      timeout: Long
    ) {
      coEvery {
        searchResultGenerator.generateSearchResults(searchTerm, SearchMode.TITLE, zimReaderContainer)
      } returns ZimSearchResultSet.Title(suggestionSearch)
      viewModel.onSearchValueChanged(searchTerm)
      recentsFromDb.tryEmit(emptyList())
      viewModel.actions.tryEmit(ScreenWasStartedFrom(FromWebView))
      testScheduler.apply {
        advanceTimeBy(timeout)
        runCurrent()
      }
    }
  }

  @Nested
  inner class StateTests {
    @Test
    fun uiState_whenInitialized_returnsDefaultState() =
      runTest {
        viewModel.uiState.test {
          val initial = awaitItem()

          assertThat(initial.searchState.searchTerm).isEqualTo("")
          assertThat(initial.searchState.recentResults).isEmpty()
          assertThat(initial.searchState.searchOrigin).isEqualTo(FromWebView)
          assertThat(initial.searchText).isEqualTo("")
          assertThat(initial.isLoading).isFalse()
        }
      }

    @Test
    fun reducer_whenSearched_returnsCombinedResult() =
      runTest {
        val searchTerm = "searchTerm"
        val searchOrigin = FromWebView
        val suggestionSearch: SuggestionSearchWrapper = mockk()
        viewModel.uiState.test {
          skipItems(1)

          emissionOf(
            searchTerm = searchTerm,
            suggestionSearch = suggestionSearch,
            databaseResults = listOf(RecentSearchListItem("", "")),
            searchOrigin = searchOrigin
          )
          advanceUntilIdle()

          skipItems(1)

          val item = awaitItem()
          assertThat(item.searchState.searchTerm).isEqualTo(searchTerm)
          assertThat(item.searchState.recentResults).isEqualTo(listOf(RecentSearchListItem("", "")))
          assertThat(item.searchState.searchOrigin).isEqualTo(searchOrigin)

          cancelAndIgnoreRemainingEvents()
        }
      }

    @Test
    fun onSearchValueChanged_whenCalled_returnsUpdatedSearchText() = runTest {
      val query = "kiwix"
      viewModel.onSearchValueChanged(query)
      advanceUntilIdle()
      assertThat(viewModel.uiState.value.searchText).isEqualTo(query)
    }

    @Test
    fun onSearchClear_whenCalled_returnsEmptyText() = runTest {
      viewModel.onSearchValueChanged("hello")
      advanceUntilIdle()
      viewModel.onSearchClear()
      advanceUntilIdle()
      assertThat(viewModel.uiState.value.searchText).isEqualTo("")
    }

    @Test
    fun onSuggestionItemClick_whenCalled_returnsEmptySpellingCorrectionSuggestions() = runTest {
      every { zimFileReader.getSuggestedSpelledWords(any(), any()) } returns listOf("suggested")
      viewModel.onSearchValueChanged("suggeste")
      advanceUntilIdle()
      viewModel.onSuggestionItemClick("suggested")
      advanceUntilIdle()
      assertThat(viewModel.uiState.value.spellingCorrectionSuggestions).isEmpty()
    }

    @Test
    fun onSuggestionItemClick_whenCalled_returnsSpellingCorrectionSuggestions() = runTest {
      val suggestion = "corrected"
      viewModel.onSuggestionItemClick(suggestion)
      advanceUntilIdle()
      assertThat(viewModel.uiState.value.searchText).isEqualTo(suggestion)
    }

    private fun emissionOf(
      searchTerm: String,
      suggestionSearch: SuggestionSearchWrapper,
      databaseResults: List<RecentSearchListItem>,
      searchOrigin: SearchOrigin
    ) {
      coEvery {
        searchResultGenerator.generateSearchResults(searchTerm, SearchMode.TITLE, zimReaderContainer)
      } returns ZimSearchResultSet.Title(suggestionSearch)
      viewModel.actions.tryEmit(Filter(searchTerm))
      recentsFromDb.tryEmit(databaseResults)
      viewModel.actions.tryEmit(ScreenWasStartedFrom(searchOrigin))
    }
  }

  @Nested
  inner class RestoreZimFile {
    @Test
    fun reopenLastZimFileIfNeeded_whenCalled_delegatesRestorationToZimFileManager() = runTest {
      coEvery { searchResultGenerator.generateSearchResults(any(), any(), any()) } returns null

      val freshViewModel = newSearchViewModel()
      freshViewModel.reopenLastZimFileIfNeeded()
      advanceUntilIdle()

      // The actual "reopen the last used ZIM file" logic (reading the stored path,
      // validating it, honouring the spell-check flag) is owned and tested by
      // ZimFileManagerTest; SearchViewModel should only delegate to it.
      coVerify { zimFileManager.restoreLastOpenedZimFileIfNeeded(showSearchSuggestionsSpellChecked) }
    }

    @Test
    fun reopenLastZimFileIfNeeded_whenCalled_passesThroughTheAppSpellCheckSetting() = runTest {
      coEvery { searchResultGenerator.generateSearchResults(any(), any(), any()) } returns null

      val freshViewModel = newSearchViewModel(showSearchSuggestionsSpellChecked = true)
      freshViewModel.reopenLastZimFileIfNeeded()
      advanceUntilIdle()

      // Regression test: the previous fix for #5313 silently defaulted this flag to
      // `false` on restore, which could re-open the archive without spell-check
      // suggestions even on builds that enable them.
      coVerify { zimFileManager.restoreLastOpenedZimFileIfNeeded(true) }
    }

    @Test
    fun reducer_whenZimFileNotYetRestored_withholdsSearchResultsUntilRestored() = runTest {
      val suggestionSearch: SuggestionSearchWrapper = mockk()
      coEvery {
        searchResultGenerator.generateSearchResults("term", SearchMode.TITLE, zimReaderContainer)
      } returns ZimSearchResultSet.Title(suggestionSearch)
      val freshViewModel = newSearchViewModel()

      freshViewModel.onSearchValueChanged("term")
      recentsFromDb.tryEmit(emptyList())
      advanceUntilIdle()

      // The reducer is gated behind reopenLastZimFileIfNeeded(), so no search results
      // should be produced until the screen triggers the restore.
      assertThat(freshViewModel.uiState.value.searchState.searchTerm).isEqualTo("")

      freshViewModel.reopenLastZimFileIfNeeded()
      advanceUntilIdle()

      assertThat(freshViewModel.uiState.value.searchState.searchTerm).isEqualTo("term")
    }
  }

  @Nested
  inner class LoadSearch {
    @Test
    fun loadMoreSearchResults_whenTypingDuringLoad_preservesNewSearchText() = runTest {
      val ioScheduler = TestCoroutineScheduler()
      val pagingViewModel = SearchViewModel(
        recentSearchRoomDao,
        zimReaderContainer,
        searchResultGenerator,
        zimFileManager,
        showSearchSuggestionsSpellChecked,
        globalSearchResultGenerator,
        kiwixDataStore,
        Mutex(),
        StandardTestDispatcher(ioScheduler)
      )
      val existingItem = RecentSearchListItem("Android", ZimFileReader.CONTENT_PREFIX)
      pagingViewModel.reopenLastZimFileIfNeeded()
      pagingViewModel.actions.tryEmit(ScreenWasStartedFrom(FromWebView))
      recentsFromDb.tryEmit(listOf(existingItem))
      advanceUntilIdle()
      ioScheduler.runCurrent()
      runCurrent()
      assertThat(pagingViewModel.uiState.value.searchList).containsExactly(existingItem)

      pagingViewModel.loadMoreSearchResults()
      runCurrent()
      assertThat(pagingViewModel.uiState.value.isLoadingMore).isTrue()
      pagingViewModel.onSearchValueChanged("Unit testi")
      ioScheduler.runCurrent()
      runCurrent()

      assertThat(pagingViewModel.uiState.value.searchText).isEqualTo("Unit testi")
    }

    @Test
    fun loadMoreSearchResults_whenSameDataReturned_doesNotUpdateSearchList() = runTest {
      val existingItem = RecentSearchListItem("kiwix", ZimFileReader.CONTENT_PREFIX)
      recentsFromDb.tryEmit(listOf(existingItem))
      viewModel.actions.tryEmit(ScreenWasStartedFrom(FromWebView))
      advanceUntilIdle()

      val listBefore = viewModel.uiState.value.searchList

      viewModel.loadMoreSearchResults()
      advanceUntilIdle()
      val listAfter = viewModel.uiState.value.searchList

      assertThat(listAfter).isEqualTo(listBefore)
      assertThat(viewModel.uiState.value.isLoadingMore).isFalse()
    }

    @Test
    fun loadMoreSearchResults_whenNewDataArrives_updatesSearchList() = runTest {
      val existingItem = RecentSearchListItem("kiwix", ZimFileReader.CONTENT_PREFIX)
      val newItem = RecentSearchListItem("new data", ZimFileReader.CONTENT_PREFIX)

      recentsFromDb.tryEmit(listOf(existingItem))
      viewModel.actions.tryEmit(ScreenWasStartedFrom(FromWebView))
      advanceUntilIdle()

      recentsFromDb.tryEmit(listOf(existingItem, newItem))
      viewModel.loadMoreSearchResults()
      advanceUntilIdle()

      val newData = viewModel.uiState.value.searchList
      assertThat(newData).containsExactly(existingItem, newItem)
      assertThat(viewModel.uiState.value.isLoadingMore).isFalse()
    }
  }

  @Nested
  inner class UiClickTests {
    @Test
    fun onItemClick_whenCalled_emitsCloseKeyboardSaveAndOpen() = runTest {
      val searchListItem = RecentSearchListItem("kiwix", ZimFileReader.CONTENT_PREFIX)
      viewModel.effects.test {
        viewModel.onItemClick(searchListItem)
        advanceUntilIdle()
        assertThat(awaitItem()).isEqualTo(CloseKeyboard)
        assertThat(awaitItem()).isInstanceOf(SaveSearchToRecents::class.java)
        assertThat(awaitItem()).isEqualTo(OpenSearchItem(searchListItem, false))
        cancelAndIgnoreRemainingEvents()
      }
    }

    @Test
    fun onItemLongClick_whenCalled_emitsCloseKeyboardAndShowDeleteDialog() = runTest {
      val searchListItem = RecentSearchListItem("kiwix", ZimFileReader.CONTENT_PREFIX)
      viewModel.effects.test {
        viewModel.onItemLongClick(searchListItem)
        advanceUntilIdle()
        assertThat(awaitItem()).isEqualTo(CloseKeyboard)
        assertThat(awaitItem()).isEqualTo(
          ShowDeleteSearchDialog(searchListItem, viewModel.actions, dialogShower)
        )
        cancelAndIgnoreRemainingEvents()
      }
    }

    @Test
    fun onNewTabIconClick_whenCalled_emitsCloseKeyboardSaveAndOpenInNewTab() = runTest {
      val searchListItem = RecentSearchListItem("kiwix", ZimFileReader.CONTENT_PREFIX)
      viewModel.effects.test {
        viewModel.onNewTabIconClick(searchListItem)
        advanceUntilIdle()
        assertThat(awaitItem()).isEqualTo(CloseKeyboard)
        assertThat(awaitItem()).isInstanceOf(SaveSearchToRecents::class.java)
        assertThat(awaitItem()).isEqualTo(OpenSearchItem(searchListItem, true))
        cancelAndIgnoreRemainingEvents()
      }
    }
  }

  @Nested
  inner class ActionMapping {
    @Test
    fun `ExitedSearch offers PopBackstack`() =
      runTest {
        actionResultsInEffects(ExitedSearch, PopBackstack)
      }

    @Test
    fun `OnItemClick offers Saves and Opens`() =
      runTest {
        val searchListItem = RecentSearchListItem("", "")
        actionResultsInEffects(
          OnItemClick(searchListItem),
          SaveSearchToRecents(
            recentSearchRoomDao,
            searchListItem,
            "id",
            viewModel.viewModelScope,
            mainDispatcherRule.dispatcher
          ),
          OpenSearchItem(searchListItem, false)
        )
      }

    @Test
    fun `OnOpenInNewTabClick offers Saves and Opens in new tab`() =
      runTest {
        val searchListItem = RecentSearchListItem("", "")
        actionResultsInEffects(
          OnOpenInNewTabClick(searchListItem),
          SaveSearchToRecents(
            recentSearchRoomDao,
            searchListItem,
            "id",
            viewModel.viewModelScope,
            mainDispatcherRule.dispatcher
          ),
          OpenSearchItem(searchListItem, true)
        )
      }

    @Test
    fun `OnItemLongClick offers Saves and Opens`() =
      runTest {
        val searchListItem = RecentSearchListItem("", "")
        actionResultsInEffects(
          OnItemLongClick(searchListItem),
          ShowDeleteSearchDialog(searchListItem, viewModel.actions, dialogShower)
        )
      }

    @Test
    fun `ConfirmedDelete offers Delete and Toast`() =
      runTest {
        val searchListItem = RecentSearchListItem("", "")
        actionResultsInEffects(
          ConfirmedDelete(searchListItem),
          DeleteRecentSearch(
            searchListItem,
            "id",
            recentSearchRoomDao,
            viewModel.viewModelScope,
            mainDispatcherRule.dispatcher
          ),
          ShowToast(R.string.delete_specific_search_toast)
        )
      }

    @Test
    fun `CreatedWithArguments offers SearchArgumentProcessing`() =
      runTest {
        val bundle = mockk<Bundle>()
        actionResultsInEffects(
          CreatedWithArguments(bundle),
          SearchArgumentProcessing(bundle, viewModel.actions, viewModel.processSearchArgument)
        )
      }

    @Test
    fun `ReceivedPromptForSpeechInput offers StartSpeechInput`() =
      runTest {
        actionResultsInEffects(
          ReceivedPromptForSpeechInput,
          StartSpeechInput(viewModel.actions)
        )
      }

    @Test
    fun `StartSpeechInputFailed offers ShowToast`() =
      runTest {
        actionResultsInEffects(
          StartSpeechInputFailed,
          ShowToast(string.speech_not_supported)
        )
      }

    @Test
    fun voiceSearchResult_whenEmitted_returnsUpdatedSearchText() = runTest {
      val voiceTerm = "kiwix"
      viewModel.actions.tryEmit(Action.VoiceSearchResult(voiceTerm))
      advanceUntilIdle()

      assertThat(viewModel.uiState.value.searchText).isEqualTo(voiceTerm)
    }

    @Test
    fun onKeyboardSubmitButtonClick_whenNoMatchFound_returnsNothing() = runTest {
      recentsFromDb.tryEmit(emptyList())
      advanceUntilIdle()

      viewModel.effects.test {
        viewModel.onKeyboardSubmitButtonClick("no match here")

        expectNoEvents()

        cancelAndIgnoreRemainingEvents()
      }
    }

    @Test
    fun closeKeyboard_whenCalled_emitsCloseKeyboardEffect() = runTest {
      actionResultsInEffects(
        Action.CloseKeyboard,
        CloseKeyboard
      )
    }

    @Test
    fun onKeyboardSubmitButtonClick_whenMatchFound_emitsCloseKeyboardAndOnItemClick() = runTest {
      val matchingItem = RecentSearchListItem("kiwix", ZimFileReader.CONTENT_PREFIX)
      recentsFromDb.tryEmit(listOf(matchingItem))
      viewModel.actions.tryEmit(ScreenWasStartedFrom(FromWebView))
      advanceUntilIdle()

      viewModel.effects.test {
        viewModel.onKeyboardSubmitButtonClick("kiwix")
        advanceUntilIdle()

        val closeKeyboardEffect = awaitItem()
        assertThat(closeKeyboardEffect).isEqualTo(CloseKeyboard)
        val saveSearchToRecentsEffect = awaitItem()
        assertThat(saveSearchToRecentsEffect).isInstanceOf(SaveSearchToRecents::class.java)
        val openSearchItemEffect = awaitItem()
        assertThat(openSearchItemEffect).isEqualTo(OpenSearchItem(matchingItem, false))

        cancelAndIgnoreRemainingEvents()
      }
    }

    @Test
    fun loadMoreSearchResults_whenCalled_returnsLoadMoreResults() = runTest {
      viewModel.actions.test {
        viewModel.loadMoreSearchResults()

        val action = awaitItem()

        assertThat(action).isInstanceOf(Action.LoadMoreResults::class.java)

        cancelAndIgnoreRemainingEvents()
      }
    }

    @Test
    fun `ActivityResultReceived offers ProcessActivityResult`() =
      runTest {
        actionResultsInEffects(
          ActivityResultReceived(0, 1, null),
          ProcessActivityResult(0, 1, null, viewModel.actions)
        )
      }

    private suspend fun TestScope.actionResultsInEffects(
      action: Action,
      vararg effects: SideEffect<*>
    ) {
      viewModel.effects.test {
        viewModel.actions.tryEmit(action)
        advanceUntilIdle()
        effects.forEach { expected ->
          assertThat(awaitItem()).isEqualTo(expected)
        }
        expectNoEvents()
      }
    }
  }

  @Nested
  inner class SearchModeAndCancellation {
    // Drive the term through the debounce path so filter keeps it; a bare Filter
    // gets reset by the idle debounce emission of the empty query.
    private fun TestScope.startSearch(term: String) {
      recentsFromDb.tryEmit(emptyList())
      viewModel.actions.tryEmit(ScreenWasStartedFrom(FromWebView))
      viewModel.onSearchValueChanged(term)
      testScheduler.advanceTimeBy(DEBOUNCE_DELAY)
      testScheduler.runCurrent()
    }

    @Test
    fun onSearchModeChanged_whenCalled_updatesSearchModeAndRegeneratesResults() = runTest {
      coEvery {
        searchResultGenerator.generateSearchResults("term", SearchMode.PAGE_CONTENT, zimReaderContainer)
      } returns null
      startSearch("term")
      advanceUntilIdle()

      viewModel.onSearchModeChanged(SearchMode.PAGE_CONTENT)
      advanceUntilIdle()

      coVerify { kiwixDataStore.setSearchMode(SearchMode.PAGE_CONTENT.name) }
      assertThat(viewModel.uiState.value.searchMode).isEqualTo(SearchMode.PAGE_CONTENT)
      coVerify {
        searchResultGenerator.generateSearchResults("term", SearchMode.PAGE_CONTENT, zimReaderContainer)
      }
    }

    @Test
    fun `superseding search cancels the previous token`() = runTest {
      startSearch("term1")
      advanceUntilIdle()
      val firstToken = viewModel.uiState.value.searchState.searchResultsWithTerm.cancelToken

      startSearch("term2")
      advanceUntilIdle()
      val secondToken = viewModel.uiState.value.searchState.searchResultsWithTerm.cancelToken

      assertThat(firstToken.isCancelled).isTrue()
      assertThat(secondToken.isCancelled).isFalse()
    }

    @Test
    fun `superseded result set is disposed`() = runTest {
      val suggestionSearch: SuggestionSearchWrapper = mockk(relaxed = true)
      coEvery {
        searchResultGenerator.generateSearchResults("term1", SearchMode.TITLE, zimReaderContainer)
      } returns ZimSearchResultSet.Title(suggestionSearch)

      startSearch("term1")
      advanceUntilIdle()
      startSearch("term2")
      advanceUntilIdle()

      verify { suggestionSearch.dispose() }
    }
  }
}
