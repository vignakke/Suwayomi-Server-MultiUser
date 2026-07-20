package suwayomi.tachidesk.graphql.queries

import com.expediagroup.graphql.generator.annotations.GraphQLDeprecated
import graphql.schema.DataFetchingEnvironment
import kotlinx.coroutines.flow.first
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.server.requireAdmin
import suwayomi.tachidesk.graphql.types.LibraryUpdateStatus
import suwayomi.tachidesk.graphql.types.UpdateStatus
import suwayomi.tachidesk.manga.impl.update.IUpdater
import suwayomi.tachidesk.server.JavalinSetup.future
import uy.kohesive.injekt.injectLazy
import java.util.concurrent.CompletableFuture

class UpdateQuery {
    private val updater: IUpdater by injectLazy()

    @GraphQLDeprecated("Replaced with libraryUpdateStatus", ReplaceWith("libraryUpdateStatus"))
    @RequireAuth
    fun updateStatus(dataFetchingEnvironment: DataFetchingEnvironment): CompletableFuture<UpdateStatus> {
        dataFetchingEnvironment.requireAdmin()
        return future {
            UpdateStatus(updater.status.first())
        }
    }

    @RequireAuth
    fun libraryUpdateStatus(dataFetchingEnvironment: DataFetchingEnvironment): CompletableFuture<LibraryUpdateStatus> {
        dataFetchingEnvironment.requireAdmin()
        return future {
            LibraryUpdateStatus(updater.getStatus())
        }
    }

    data class LastUpdateTimestampPayload(
        val timestamp: Long,
    )

    @RequireAuth
    fun lastUpdateTimestamp(dataFetchingEnvironment: DataFetchingEnvironment): LastUpdateTimestampPayload {
        dataFetchingEnvironment.requireAdmin()
        return LastUpdateTimestampPayload(updater.getLastUpdateTimestamp())
    }
}
