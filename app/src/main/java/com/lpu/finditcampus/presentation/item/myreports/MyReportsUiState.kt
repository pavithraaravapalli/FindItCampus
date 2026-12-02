package com.lpu.finditcampus.presentation.item.myreports

import com.lpu.finditcampus.domain.model.Item

data class MyReportsUiState(
    val items: List<Item> = emptyList(),
    val isLoading: Boolean = false,
    val isActionInProgress: Boolean = false,
    val generalMessage: String? = null,
    val generalError: String? = null,
    val itemToDelete: Item? = null
)
