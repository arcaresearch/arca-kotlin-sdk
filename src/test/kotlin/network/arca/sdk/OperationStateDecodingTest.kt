package network.arca.sdk

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import network.arca.sdk.internal.arcaJson
import network.arca.sdk.models.ArcaObjectDetailResponse
import network.arca.sdk.models.OperationState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Production, 2026-11-15 to 2026-11-21 (Gobi Live): two users could not read
 * their trading account at all. `watchExchangeState` starts by fetching the
 * object's detail, which lists the object's latest operations, and one of them
 * was a bracket order parked in `pending_review`. [OperationState] had no such
 * constant, so the whole detail response failed to decode until the operation
 * left that state six days later.
 */
class OperationStateDecodingTest {
    /**
     * The object detail of that account, reduced to what matters: the parked
     * bracket as the server sent it, a state no SDK version knows yet, and an
     * ordinary completed order.
     */
    private val detailJson = """
        {"object":{"id":"obj_1kgydawnmq6v3ayfbxrd8r0rjy","realmId":"rlm_1","path":"/users/a/trading/b","type":"exchange","status":"active","systemOwned":false,"createdAt":"t","updatedAt":"t"},
         "operations":[
           {"id":"opr_30eekem6ef8b5rkf2kwcxmvga2","realmId":"rlm_1","path":"/op/order/a/df2bb204","type":"order","state":"pending_review",
            "targetArcaPath":"/users/a/trading/b",
            "input":"{\"exchangeObjectId\":\"obj_1kgydawnmq6v3ayfbxrd8r0rjy\",\"grouping\":\"normalTpsl\",\"orders\":[{\"market\":\"hl:0:SOPH\",\"side\":\"buy\",\"size\":\"4647\",\"orderType\":\"MARKET\"}]}",
            "outcome":"{\"status\":\"pending_review\",\"reason\":\"batch_order_outcome_unknown\",\"diagnostic\":{},\"swept\":true}",
            "createdAt":"2026-11-15T00:02:58.614144Z","updatedAt":"2026-11-15T00:08:04.693637Z"},
           {"id":"opr_future","realmId":"rlm_1","path":"/op/order/a/future","type":"order","state":"a_state_added_later",
            "createdAt":"t","updatedAt":"t"},
           {"id":"opr_done","realmId":"rlm_1","path":"/op/order/a/done","type":"order","state":"completed",
            "createdAt":"t","updatedAt":"t"}],
         "events":[],"deltas":[],"balances":[]}
    """.trimIndent()

    @Test
    fun objectDetailWithAnOperationInReviewStillDecodes() {
        val detail = arcaJson.decodeFromString<ArcaObjectDetailResponse>(detailJson)

        assertEquals(
            listOf(OperationState.PENDING_REVIEW, OperationState.UNKNOWN, OperationState.COMPLETED),
            detail.operations.map { it.state },
        )
        // An operation in review, or in a state this SDK does not know, is not finished.
        assertEquals(listOf(false, false, true), detail.operations.map { it.state.isTerminal })
        assertEquals("/users/a/trading/b", detail.`object`.path)
    }

    @Test
    fun operationStateRoundTripsKnownValuesAndNeverThrowsOnNewOnes() {
        val known = mapOf(
            "pending" to OperationState.PENDING,
            "pending_review" to OperationState.PENDING_REVIEW,
            "completed" to OperationState.COMPLETED,
            "failed" to OperationState.FAILED,
            "expired" to OperationState.EXPIRED,
        )
        for ((wire, state) in known) {
            assertEquals(state, arcaJson.decodeFromString<OperationState>("\"$wire\""))
            assertEquals("\"$wire\"", arcaJson.encodeToString(state))
        }
        assertEquals(OperationState.UNKNOWN, arcaJson.decodeFromString<OperationState>("\"quarantined\""))
    }

    /**
     * The token tells the server this build can read any operation state, so
     * it need not present `pending_review` as `pending`.
     */
    @Test
    fun sdkAdvertisesThatItReadsAnyOperationState() {
        assertTrue(ArcaClient.ADVERTISED_CAPABILITIES.contains("open-operation-states"))
    }
}
