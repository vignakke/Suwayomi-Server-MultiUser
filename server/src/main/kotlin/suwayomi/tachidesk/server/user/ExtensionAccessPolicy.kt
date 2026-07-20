package suwayomi.tachidesk.server.user

import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.PublishedExtensionTable
import suwayomi.tachidesk.manga.model.table.SourceTable
import suwayomi.tachidesk.server.user.model.table.UserRole

object ExtensionAccessPolicy {
    private fun publishedInstalledExtensionIds() =
        ExtensionTable
            .innerJoin(PublishedExtensionTable)
            .select(ExtensionTable.id)
            .where { ExtensionTable.isInstalled eq true }

    fun extensionAccess(user: AuthenticatedUser): Op<Boolean>? =
        if (user.role == UserRole.ADMIN) {
            null
        } else {
            ExtensionTable.id inSubQuery publishedInstalledExtensionIds()
        }

    fun sourceAccess(user: AuthenticatedUser): Op<Boolean>? =
        if (user.role == UserRole.ADMIN) null else SourceTable.extension inSubQuery publishedInstalledExtensionIds()

    fun mangaAccess(user: AuthenticatedUser): Op<Boolean>? =
        if (user.role == UserRole.ADMIN) {
            null
        } else {
            MangaTable.sourceReference inSubQuery
                SourceTable.select(SourceTable.id).where { SourceTable.extension inSubQuery publishedInstalledExtensionIds() }
        }

    fun chapterAccess(user: AuthenticatedUser): Op<Boolean>? =
        mangaAccess(user)?.let {
            ChapterTable.manga inSubQuery MangaTable.select(MangaTable.id).where { it }
        }

    fun requireSourceAccess(
        user: AuthenticatedUser,
        sourceId: Long,
    ) {
        val access = sourceAccess(user) ?: return
        if (transaction { !SourceTable.selectAll().where { (SourceTable.id eq sourceId) and access }.any() }) throw ForbiddenException()
    }

    fun requireMangaAccess(
        user: AuthenticatedUser,
        mangaId: Int,
    ) {
        val access = mangaAccess(user) ?: return
        if (transaction { !MangaTable.selectAll().where { (MangaTable.id eq mangaId) and access }.any() }) throw ForbiddenException()
    }

    fun requireChapterAccess(
        user: AuthenticatedUser,
        chapterId: Int,
    ) {
        val access = chapterAccess(user) ?: return
        if (transaction { !ChapterTable.selectAll().where { (ChapterTable.id eq chapterId) and access }.any() }) throw ForbiddenException()
    }

    fun isPublished(pkgName: String): Boolean =
        transaction {
            ExtensionTable
                .innerJoin(PublishedExtensionTable)
                .selectAll()
                .where { (ExtensionTable.pkgName eq pkgName) and (ExtensionTable.isInstalled eq true) }
                .any()
        }
}
