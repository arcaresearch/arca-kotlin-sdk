package network.arca.sdk.models

import kotlinx.serialization.Serializable
import network.arca.sdk.OperationResponse
import network.arca.sdk.RealmId
import network.arca.sdk.SimAccountId
import network.arca.sdk.SimFillId
import network.arca.sdk.SimOrderId
import network.arca.sdk.SimPositionId

// MARK: - Exchange state

/**
 * The venue account. For an ATLAS trading account (`stateSource ==
 * "atlas_records"`) Arca has no record of a name or of venue timestamps, and
 * before the venue confirms the account it has no id either: each of those
 * decodes as an empty string rather than failing the read.
 */
@Serializable
public data class SimAccount(
    public val id: SimAccountId = SimAccountId(""),
    public val realmId: RealmId = RealmId(""),
    public val name: String = "",
    public val createdAt: String = "",
    public val updatedAt: String = "",
)

/**
 * The account's margin and equity. For an ATLAS trading account Arca serves
 * only what its records give ([equity], [availableToWithdraw], [totalRawUsd],
 * as of `observedAt`); a figure it has no record of decodes as an empty
 * string, which means unknown, never zero.
 */
@Serializable
public data class SimMarginSummary(
    public val equity: String = "",
    public val initialMarginUsed: String = "",
    public val maintenanceMarginRequired: String = "",
    public val availableToWithdraw: String = "",
    public val totalNtlPos: String = "",
    public val totalUnrealizedPnl: String = "",
    public val totalRawUsd: String? = null,
    /**
     * The account's distance to liquidation where the venue reports one (ATLAS:
     * the cross margin balance less cross maintenance margin). Null on
     * Hyperliquid.
     */
    public val maintenanceBuffer: String? = null,
    /**
     * The cross book's USDT on an ATLAS account, served only when the venue's
     * own figures say the liquidation arithmetic holds (no haircut collateral);
     * without it there is no liquidation estimate. Null on Hyperliquid.
     */
    public val crossUsdtQuantity: String? = null,
)

@Serializable
public data class SimPosition(
    public val id: SimPositionId,
    public val accountId: SimAccountId? = null,
    public val realmId: RealmId? = null,
    public val market: String,
    public val side: PositionSide,
    public val size: String,
    /** Empty when Arca has no booked entry price (an ATLAS position may lack one). */
    public val entryPrice: String = "",
    public val leverage: Int,
    /** Empty for an ATLAS position: Arca has no record of its margin. Unknown, not zero. */
    public val marginUsed: String = "",
    /** Margin mode. Isolated positions carry their own collateral. */
    public val marginMode: MarginMode = MarginMode.CROSS,
    /** Locked collateral for an isolated position; null for cross positions. */
    public val isolatedMargin: String? = null,
    public val unsettledFundingUsd: String? = null,
    public val liquidationPrice: String? = null,
    public val unrealizedPnl: String? = null,
    public val returnOnEquity: String? = null,
    public val positionValue: String? = null,
    public val error: String? = null,
    public val cumulativeFunding: String? = null,
    public val cumulativeFee: String? = null,
    public val cumulativeExchangeFee: String? = null,
    public val cumulativePlatformFee: String? = null,
    public val cumulativeBuilderFee: String? = null,
    /**
     * When the current open lot began — the same lot boundary the `cumulative*`
     * fields use. Survives increases, partial reduces, and leverage / margin
     * changes; resets on a flip through zero or a reopen after a full close.
     * Derived from platform fill history, so it means the same thing on every
     * venue; null when no history exists to derive it from.
     */
    public val createdAt: String? = null,
    public val updatedAt: String? = null,
)

@Serializable
internal data class PositionListResponse(
    val positions: List<SimPosition>,
    val total: Int,
)

@Serializable
internal data class OrderListResponse(
    val orders: List<SimOrder>,
    val total: Int,
)

@Serializable
public data class SimOrder(
    public val id: SimOrderId,
    public val accountId: SimAccountId? = null,
    public val realmId: RealmId? = null,
    public val market: String,
    public val side: OrderSide,
    public val orderType: OrderType,
    public val price: String? = null,
    public val size: String,
    public val filledSize: String,
    public val avgFillPrice: String? = null,
    public val status: OrderStatus,
    public val reduceOnly: Boolean,
    public val timeInForce: TimeInForce,
    public val leverage: Int,
    public val builderFeeBps: Int? = null,
    public val isTrigger: Boolean? = null,
    public val triggerPx: String? = null,
    public val isMarket: Boolean? = null,
    public val tpsl: String? = null,
    /** True for an unsized ("size to max") TP/SL that closes the whole position. */
    public val sizeToMax: Boolean? = null,
    /** Links the legs of a TP/SL bracket for one-cancels-the-other behavior. */
    public val ocoGroupId: String? = null,
    /** Why a cancelled order was cancelled. Null unless `status == CANCELLED`. */
    public val cancelReason: String? = null,
    public val createdAt: String? = null,
    public val updatedAt: String? = null,
    /**
     * ATLAS trading accounts only, on `listOrders`: `true` for an order placed
     * on the account outside Arca (the owner's own key or another app's),
     * `false` for one Arca placed. Null on every other venue.
     */
    public val placedOutsideArca: Boolean? = null,
    /**
     * An ATLAS order's own words from the venue, present only when [status]
     * or [timeInForce] (always one of the shared values) is not their exact
     * equivalent: `accepted` is PENDING, `expired` CANCELLED, `rejected`
     * FAILED, a post-only order ALO. Null on every other venue.
     */
    public val venueStatus: String? = null,
    public val venueTimeInForce: String? = null,
) {
    /** True when the order reached a terminal status and has at least one fill. */
    public val isTerminalWithFills: Boolean
        get() = when (status) {
            OrderStatus.FILLED -> (filledSize.toBigDecimalOrNull()?.signum() == 1)
            OrderStatus.CANCELLED -> (filledSize.toBigDecimalOrNull()?.signum() == 1)
            else -> false
        }

    /** True when partially filled and the remainder cancelled (IOC semantics). */
    public val isPartiallyFilled: Boolean
        get() = status == OrderStatus.CANCELLED && (filledSize.toBigDecimalOrNull()?.signum() == 1) && filledSize != size

    /** True when this is a trigger (TP/SL) order. */
    public val isTriggerOrder: Boolean
        get() = isTrigger == true
}

@Serializable
public data class SimFill(
    public val id: SimFillId,
    public val orderId: SimOrderId,
    /**
     * Client order id (Hyperliquid cloid). A `normalTpsl` bracket child is not
     * a live venue order until the entry fills and the venue arms it — until
     * then it has no venue [orderId], so its fills correlate only by [cloid].
     */
    public val cloid: String? = null,
    public val accountId: SimAccountId? = null,
    public val realmId: RealmId? = null,
    public val market: String,
    public val side: OrderSide,
    public val price: String,
    public val size: String,
    public val fee: String,
    public val builderFee: String? = null,
    public val platformFee: String? = null,
    public val realizedPnl: String? = null,
    public val isLiquidation: Boolean,
    public val createdAt: String? = null,
    public val fillId: String? = null,
    public val isOptimistic: Boolean = false,
)

/**
 * The funding of one position, as an `exchange.funding` event carries it.
 * [payment] is signed: negative means the account paid.
 *
 * On the simulated venue [settled] says which of two kinds the event is. `false` is a
 * notice of one hour's amount; nothing is booked yet, and [accountId] is empty. `true` is
 * the booking. It can cover several hours, those of earlier notices included, so [side],
 * [size], [price] and [fundingRate] are empty. Add up one kind or the other, never both.
 * On other venues [settled] is `null` and the event is the venue's own payment.
 */
@Serializable
public data class FundingPayment(
    public val accountId: String = "",
    public val market: String,
    public val side: String = "",
    public val size: String = "",
    public val price: String = "",
    public val fundingRate: String = "",
    public val payment: String,
    public val settled: Boolean? = null,
)

@Serializable
public data class SimFeeTierEntry(
    public val tier: Int,
    public val label: String,
    public val minVolume14d: Int,
    public val takerBps: Int,
    public val makerBps: Int,
)

@Serializable
public data class SimFeeRates(
    public val taker: String,
    public val maker: String,
    public val platformFee: String? = null,
    public val tier: Int? = null,
    public val tierLabel: String? = null,
    public val volume14d: String? = null,
    public val schedule: List<SimFeeTierEntry>? = null,
)

/** A pending order operation projected as a structured intent. */
@Serializable
public data class ExchangeIntent(
    public val operationId: String,
    public val operationPath: String,
    public val market: String,
    public val side: String,
    public val size: String,
    public val orderType: String,
    public val reduceOnly: Boolean,
    public val createdAt: String,
)

@Serializable
public data class ExchangeState(
    public val stateRefreshIntervalMs: Long? = null,
    public val account: SimAccount,
    /** Every figure empty (unknown) for an ATLAS account with no stored reading, which has no margin summary. */
    public val marginSummary: SimMarginSummary = SimMarginSummary(),
    public val crossMarginSummary: SimMarginSummary? = null,
    public val crossMaintenanceMarginUsed: String? = null,
    public val positions: List<SimPosition> = emptyList(),
    public val openOrders: List<SimOrder> = emptyList(),
    public val feeRates: SimFeeRates? = null,
    /** Pending order operations that haven't settled yet. */
    public val pendingIntents: List<ExchangeIntent>? = null,
    /**
     * When [PricingMode.SERVER], price-derived fields are server-authoritative
     * and the SDK does not recompute them from mids. Absent ⇒ [PricingMode.CLIENT].
     */
    public val pricingMode: PricingMode? = null,
    /**
     * The venue's collateral rule for this account. Absent on venues that have
     * not declared a model, which clients read as "no reservation".
     */
    public val collateralModel: CollateralModel? = null,
    /** Platform mirror allocation; absent until the capability is enabled. */
    public val tradingAllocation: TradingAllocationState? = null,
    public val financialInputId: String? = null,
    public val mirrorUnsettledFunding: String? = null,
    /**
     * Every venue-confirmed execution the ledger behind this observation has
     * not folded into [positions] and [marginSummary] yet. Compose with
     * [projectedPositions]; keep the previous money while [isAccountingSettled]
     * is false. Null/empty when nothing is pending, and on venues whose
     * accounting is synchronous with execution. See [AccountingPendingExecution].
     */
    public val accountingPending: List<AccountingPendingExecution>? = null,
    /**
     * When the platform began the read this observation came from (RFC 3339,
     * nanoseconds). Observations of one account are ordered by it; see
     * [observedBefore]. Null from a platform that predates the field.
     */
    public val observedAt: String? = null,
    /**
     * "fold" when this state was computed by the platform's own Hyperliquid
     * account fold from Arca's records rather than read from the venue;
     * [observedAt] is then the fold's publication time. Null on a venue read.
     */
    public val stateSource: String? = null,
)

/**
 * How a venue decides whether an account's free collateral can back an order on
 * a perp dex other than the venue-native one.
 *
 * This is a venue rule, not a market property, and the two venues answer it
 * differently over *identical* market ids: the live `hl` venue reserves
 * `max(marginNative, rate * notionalNative)` behind the open positions before
 * collateral can move to another dex. The `hl-sim` paper venue defaults to
 * one pool and can opt in per account or realm. Both publish `hl:<dexIndex>:<symbol>`,
 * so a client inspecting the market id cannot tell them apart.
 *
 * Absent means no reservation — read it that way rather than guessing.
 */
@Serializable
public data class CollateralModel(
    /**
     * Whether collateral already backing open positions is held back from a
     * perp dex other than the venue-native one.
     *
     * When true the account has exactly **two** buying-power numbers, and
     * [ActiveAssetData.availability] reports both:
     *
     * ```
     * native   = equity - totalMargin              (the venue-native dex)
     * crossDex = totalCollateral - reserved        (EVERY other dex, shared)
     * reserved = max(marginNative, rate * notionalNative) + marginOnOtherDexes
     * ```
     *
     * The notional floor applies to the **native dex only**; a position on any
     * other dex contributes just its own margin, uniformly, everywhere. So only
     * a native position above `1/rate` leverage separates the two numbers — the
     * shared pool is charged as if it had been opened at exactly `1/rate`.
     */
    public val crossDexReservationEnforced: Boolean,
    /**
     * The notional fraction in that formula (`"0.1"` on Hyperliquid). Also the
     * leverage threshold: below `1/rate` on the native dex the margin term wins
     * and there is no gap between the two numbers at all.
     */
    public val crossDexReservationRate: String? = null,
    /**
     * The account's whole settlement-asset pool (spot USDC on Hyperliquid),
     * before any of it is committed to a perp dex.
     *
     * Sent because it is **price-invariant** — it is cash — so a client can
     * recompute the reservation exactly against live marks between state reads.
     * Do not substitute equity: equity carries unrealized P&L and moves with
     * the mark.
     */
    public val totalCollateralUsd: String? = null,
    /**
     * The venue's own evaluation of its rule, at the marks of this read.
     *
     * An **anchor**, not a substitute for deriving: [crossDexAvailableUsd] is a
     * fraction of live native notional, so it goes stale as soon as the mark
     * moves. A client driving a slider keeps recomputing from
     * [totalCollateralUsd] (cash, which does not move) plus re-marked positions
     * — see [marketAvailability] — and treats these as what that recomputation
     * should equal at the instant of the read.
     *
     * Absent on venues that declare no rule, and on servers older than
     * 2026-08-30. Absent is not zero.
     */
    public val nativeAvailableUsd: String? = null,
    public val crossDexAvailableUsd: String? = null,
)

/**
 * Both buying-power numbers for an account, and which one this market uses.
 * See [CollateralModel].
 */
@Serializable
public data class AvailabilityBreakdown(
    /**
     * Whether *this* market draws on the shared cross-dex pool rather than the
     * native dex's own budget — true for a market on any non-native perp dex
     * when the venue declares a reservation.
     *
     * This is the flag to gate reservation-aware UI on: it is both the
     * capability signal (absent on older SDKs) and the per-market state.
     */
    public val reservationEnforced: Boolean,
    /**
     * Buying power on every non-native perp dex. One number, shared by all of
     * them — a position on one costs its margin on all the others equally.
     */
    public val crossDexAvailableUsd: String,
    /**
     * Buying power on the venue-native dex (`equity - totalMargin`). Equal to
     * [crossDexAvailableUsd] unless a native position is levered above
     * `1/reservationRate`; that is the only thing that separates them.
     */
    public val nativeAvailableUsd: String,
    /** The venue's notional fraction (`"0.1"`), or `"0"` when nothing applies. */
    public val reservationRate: String,
)

@Serializable
public data class SimOrderWithFills(
    public val order: SimOrder,
    public val fills: List<SimFill>,
    public val fillsComplete: Boolean? = null,
)

// MARK: - Active asset data

@Serializable
public data class LeverageInfo(
    public val type: LeverageType,
    public val value: Int,
)

@Serializable
public data class ActiveAssetData(
    public val market: String,
    public val leverage: LeverageInfo,
    public val maxBuySize: String,
    public val maxSellSize: String,
    public val maxBuyUsd: String,
    public val maxSellUsd: String,
    /**
     * Raw available margin in USD **for this market**. Direction-agnostic; use
     * for "buying power" display.
     *
     * Normally cross equity minus cross **initial** margin. On a venue that
     * declares a cross-dex reservation ([CollateralModel]), a market on a
     * non-native perp dex instead draws on the shared cross-dex pool, which is
     * smaller whenever a native position is levered above `1/rate` — see
     * [availability] for both numbers side by side.
     *
     * Not the same as `withdrawable` on the exchange state, which is cross
     * equity minus cross **maintenance** margin. Maintenance is the lower
     * requirement, so `withdrawable` is normally the larger number, and this
     * value can go negative while the account is still solvent.
     */
    public val availableToTrade: String,
    public val markPx: String,
    public val feeRate: String,
    public val maintenanceMarginRate: String,
    public val marginTiers: List<MarginTier>? = null,
    public val bidPx: String? = null,
    public val askPx: String? = null,
    /**
     * The part of [maxBuySize] that reduces an open short, in tokens.
     *
     * `maxBuySize == maxBuyReduceSize + maxBuyOpenSize`. This leg is the open
     * position's size when a buy closes it, and `"0"` otherwise. It is always
     * available: a strictly-reducing order lowers both the initial and the
     * maintenance requirement, so it is never refused for balance.
     *
     * `null` on venues that do not report the split (Hyperliquid) — treat that
     * as "unknown", not as `"0"`.
     */
    public val maxBuyReduceSize: String? = null,
    /**
     * The part of [maxBuySize] that opens new long exposure, in tokens. This is
     * the leg constrained by collateral. See [maxBuyReduceSize].
     */
    public val maxBuyOpenSize: String? = null,
    /** The part of [maxSellSize] that reduces an open long, in tokens. See [maxBuyReduceSize]. */
    public val maxSellReduceSize: String? = null,
    /** The part of [maxSellSize] that opens new short exposure, in tokens. See [maxBuyReduceSize]. */
    public val maxSellOpenSize: String? = null,
    /**
     * Both of the account's buying-power numbers and which one this market
     * uses. Present whenever the client derived the figure
     * ([Arca.watchMaxOrderSize]); absent on older SDKs. See
     * [AvailabilityBreakdown].
     */
    public val availability: AvailabilityBreakdown? = null,
)

/** Per-asset fee rate entry returned by `getAssetFees`. */
@Serializable
public data class AssetFeeEntry(
    public val market: String,
    public val takerFeeRate: String,
    public val makerFeeRate: String,
)

// MARK: - Order breakdown (pure-client calculator types)

/** How `amount` should be interpreted by `orderBreakdown`. */
public enum class OrderBreakdownAmountType(public val wire: String) {
    SPEND("spend"),
    NOTIONAL("notional"),
    TOKENS("tokens"),
}

/** Existing same-coin position passed via [OrderBreakdownAccountContext]. */
public data class OrderBreakdownExistingPosition(
    public val side: PositionSide,
    public val size: String,
    public val entryPrice: String,
)

/** Account-wide context required to produce a cross-margin liquidation estimate. */
public data class OrderBreakdownAccountContext(
    public val equity: String,
    public val otherMaintenanceMargin: String,
    public val existingPosition: OrderBreakdownExistingPosition? = null,
)

/**
 * Input options for `orderBreakdown`. When [maintenanceMarginRate] is provided,
 * [accountContext] must also be provided so the returned
 * `estimatedLiquidationPrice` reflects cross-margin reality.
 */
public data class OrderBreakdownOptions(
    public val amount: String,
    public val amountType: OrderBreakdownAmountType,
    public val leverage: Int,
    public val feeRate: String,
    public val price: String,
    public val side: OrderSide,
    public val szDecimals: Int = 5,
    public val maintenanceMarginRate: String? = null,
    public val accountContext: OrderBreakdownAccountContext? = null,
    public val marginTiers: List<MarginTier>? = null,
)

/** Result of `orderBreakdown`. */
public data class OrderBreakdown(
    public val tokens: String,
    public val notionalUsd: String,
    public val marginRequired: String,
    public val estimatedFee: String,
    public val totalSpend: String,
    public val price: String,
    public val feeRate: String,
    public val effectiveLeverage: String? = null,
    public val effectiveMaintenanceMarginRate: String? = null,
    public val nextTierThreshold: String? = null,
    public val estimatedLiquidationPrice: String? = null,
)

// MARK: - Leverage

@Serializable
public data class UpdateLeverageResponse(
    public val accountId: String,
    public val market: String,
    /** Null when GLL applicable risk is unavailable; never zero. */
    public val leverage: Int?,
    public val previousLeverage: Int?,
    public val mode: LeveragePreferenceMode? = null,
    public val intendedLeverage: Int? = null,
    public val revision: String? = null,
    public val projectionUnavailable: Boolean? = null,
    public val commandId: String? = null,
)

@Serializable
public data class LeverageSetting(
    public val market: String,
    public val leverage: Int?,
    public val marginMode: MarginMode,
    public val mode: LeveragePreferenceMode? = null,
    public val intendedLeverage: Int? = null,
    public val inputId: String? = null,
)

@Serializable
public data class UpdateIsolatedMarginResponse(
    public val accountId: String,
    public val market: String,
    public val isolatedMargin: String,
    public val liquidationPrice: String,
)

@Serializable
public data class SetMarginModeResponse(
    public val accountId: String,
    public val market: String,
    public val marginMode: MarginMode,
)

// MARK: - Order operation

@Serializable
public data class OrderOperationResponse(
    override val operation: Operation,
) : OperationResponse {
    override fun withOperation(operation: Operation): OrderOperationResponse = copy(operation = operation)
}

// MARK: - Fee target

@Serializable
public data class FeeTarget(
    public val arcaPath: String,
    public val percentage: Int,
)

// MARK: - Order limits

/**
 * Static venue-wide order limits returned by [network.arca.sdk.getOrderLimits].
 * Hyperliquid enforces a $10 minimum notional (`size * price`) on every
 * non-reduce-only order. Reduce-only orders and unsized (`sizeToMax`) triggers
 * are exempt so dust positions can always be closed.
 */
public data class OrderLimits(
    /** Minimum order notional in USD (size * price). Hyperliquid: 10. */
    public val minOrderNotionalUsd: Double,
)

/**
 * The smallest valid order for a market at a given price, returned by
 * [network.arca.sdk.getMinOrderSize].
 */
public data class MinOrderSize(
    /**
     * Minimum order size in base-asset units (decimal string), rounded up to
     * the market's `szDecimals` precision. For exempt orders this is a single
     * size tick (`10^-szDecimals`).
     */
    public val minSize: String,
    /** USD notional floor applied. Zero for exempt (reduce-only / unsized-trigger) orders. */
    public val minNotionalUsd: Double,
)

/** Result of [network.arca.sdk.validateOrderSize]. */
public data class OrderSizeValidation(
    /** True when the order clears the minimum (or is exempt). */
    public val ok: Boolean,
    /** The minimum order size in base-asset units. */
    public val minSize: String,
    /** USD notional floor applied. Zero for exempt orders. */
    public val minNotionalUsd: Double,
    /** Human-readable explanation when [ok] is false; null when valid. */
    public val reason: String? = null,
)
