package com.ohrbit.app.ui.common

import com.ohrbit.app.AppContainer
import com.ohrbit.app.media.EmbeddedCoverImage

/**
 * What Coil loads for a book's cover: the server's image, or for a book the server has no cover
 * for, the one inside its audio file (an Opus book's AVIF cover, which servers don't extract).
 */
fun AppContainer.coverModel(bookId: Int, hasCover: Boolean, coverVersion: String?, thumbnail: Boolean): Any? =
    if (hasCover) api.coverUrl(bookId, coverVersion.orEmpty(), thumbnail)
    else EmbeddedCoverImage(activeProvider.value, bookId, coverVersion.orEmpty())
