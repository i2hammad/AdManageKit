package com.i2hammad.admanagekit.billing;

import android.app.Activity;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.AcknowledgePurchaseResponseListener;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.ConsumeParams;
import com.android.billingclient.api.ConsumeResponseListener;
import com.android.billingclient.api.GetBillingConfigParams;
import com.android.billingclient.api.InAppMessageParams;
import com.android.billingclient.api.InAppMessageResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.ProductDetailsResponseListener;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryProductDetailsResult;
import com.android.billingclient.api.QueryPurchasesParams;
import com.android.billingclient.api.SubscriptionManagementActionFlowParams;
import com.android.billingclient.api.SubscriptionManagementActionFlowParams.SubscriptionManagementAction;
import com.android.billingclient.api.UnfetchedProduct;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Currency;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class AppPurchase {

    private static final String Tag = "AppPurchase";
    public static final String PRODUCT_ID_TEST = "android.test.purchased";

    private static volatile AppPurchase appPurchase;

    private Application application;
    private BillingClient billingClient;
    private AtomicBoolean isServiceConnected = new AtomicBoolean(false);
    private PurchaseListener purchaseListener;
    private UpdatePurchaseListener updatePurchaseListener;
    private BillingListener billingListener;

    private Map<String, ProductDetails> productDetailsMap = new ConcurrentHashMap<>();
    private final Map<String, ProductDetails> inAppProductDetailsMap = new ConcurrentHashMap<>();
    private final Map<String, ProductDetails> subProductDetailsMap = new ConcurrentHashMap<>();

    public boolean isBillingAvailable;
    public Boolean isBillingInitialized = Boolean.FALSE;

    private List<PurchaseResult> purchaseResultList = new CopyOnWriteArrayList<>();
    private List<String> stringList = new CopyOnWriteArrayList<>();
    private List<PurchaseItem> purchaseItemList = new ArrayList<>();
    private List<String> subProductIdList = new CopyOnWriteArrayList<>();
    private List<String> inAppProductIdList = new CopyOnWriteArrayList<>();

    private Handler handler;
    private Runnable runnable;
    // All public listener callbacks are delivered on the main thread; billing
    // library response listeners may run on a background thread.
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    // Ensures onInitBillingFinished fires exactly once per initBilling() cycle,
    // whether from setup success/failure, verifyPurchased, or the timeout.
    private final AtomicBoolean initBillingFinishedNotified = new AtomicBoolean(false);
    private boolean debugMode = false;
    private String price = "2.89$";
    @Deprecated
    private boolean consumePurchase = false;
    private String oldPrice = "3.50$";

    private PurchaseHistoryListener purchaseHistoryListener;
    private SubscriptionVerificationCallback subscriptionVerificationCallback;
    private boolean isPurchased = false;
    private double discount = 1.0d;
    private String idPurchased = "";
    private String currentProductId = "";
    private int currentTypeIAP = 0;

    // Applied to every billing flow launched through this class. Null/false by
    // default so existing integrations see byte-identical flow params.
    private String obfuscatedAccountId;
    private String obfuscatedProfileId;
    private boolean offerPersonalized = false;

    private ProductDetailsListener productDetailsListener;
    private BillingEventListener billingEventListener;
    /** Purchases waiting for payment, by token. They grant nothing. */
    private final Map<String, PurchaseResult> pendingPurchases = new ConcurrentHashMap<>();
    /** Play can report one failed launch both in its return value and to the purchases listener. */
    private final AtomicBoolean flowErrorReported = new AtomicBoolean(false);
    private static final int MAX_SUBSCRIPTION_ITEMS = 50;
    private static final String SUBSCRIPTION_CENTER_URL = "https://play.google.com/store/account/subscriptions";
    // Products Play declined to return details for, keyed by product id, from the
    // most recent query of each type. Cleared per product type on each query.
    private final Map<String, UnfetchedProduct> unfetchedProducts = new ConcurrentHashMap<>();

    // Waits before each automatic retry of a failed billing setup or product-details query.
    // Play answers ERROR ("An internal error occurred.") or SERVICE_UNAVAILABLE often enough
    // that a single attempt left a real share of installs with no prices for the whole
    // process, and every purchase then failed with "Billing not initialized".
    /** A startConnection() call is waiting for its answer; a second one would fail at once. */
    private final AtomicBoolean isConnecting = new AtomicBoolean(false);
    private final Runnable setupRetry = this::connectToGooglePlayBilling;
    /** Tokens this process acknowledged. Purchase objects queried earlier still say otherwise. */
    private final Set<String> acknowledgedTokens = Collections.synchronizedSet(new HashSet<>());
    /** Token of the subscription the plan change on screen replaces right away, if any. */
    private volatile String replacedPurchaseToken;

    private static final long[] RETRY_DELAYS_MS = {2_000L, 5_000L, 15_000L};
    // Consecutive failures per product type, and of setup; reset on success and by initBilling.
    private final Map<String, Integer> productQueryFailures = new ConcurrentHashMap<>();
    private final AtomicInteger setupFailures = new AtomicInteger(0);

    private AppPurchase() {
    }

    public static AppPurchase getInstance() {
        if (appPurchase == null) {
            synchronized (AppPurchase.class) {
                if (appPurchase == null) {
                    appPurchase = new AppPurchase();
                }
            }
        }
        return appPurchase;
    }

    public void initBilling(Application application, List<PurchaseItem> purchaseItemList) {
        // Copy to avoid mutating the caller-owned list.
        List<PurchaseItem> purchaseItems = new ArrayList<>(purchaseItemList);
        if (debugMode) {
            purchaseItems.add(new PurchaseItem(PRODUCT_ID_TEST, "", TYPE_IAP.PURCHASE));
        }
        this.application = application;
        this.purchaseItemList = purchaseItems;
        addItemsToList(purchaseItems);
        if (billingClient != null) {
            // Avoid two live clients with registered PurchasesUpdatedListeners.
            billingClient.endConnection();
            isServiceConnected.set(false);
        }
        mainHandler.removeCallbacks(setupRetry);
        isConnecting.set(false);
        initBillingFinishedNotified.set(false);
        setupFailures.set(0);
        productQueryFailures.clear();
        Log.d(Tag, "initBilling: building client, debugMode=" + debugMode
                + " inapp=" + inAppProductIdList.size() + " subs=" + subProductIdList.size());
        billingClient = BillingClient.newBuilder(application)
                .setListener(purchasesUpdatedListener)
                .enablePendingPurchases(PendingPurchasesParams.newBuilder()
                        .enableOneTimeProducts()
                        .enablePrepaidPlans()
                        .build())
                .enableAutoServiceReconnection()
                .build();
        connectToGooglePlayBilling();
    }

    @Deprecated
    public void initBilling(Application application, List<String> listINAPId, List<String> listSubsId) {
        List<PurchaseItem> purchaseItems = new ArrayList<>();
        for (String id : listINAPId) {
            purchaseItems.add(new PurchaseItem(id, "", TYPE_IAP.PURCHASE));
        }
        for (String id : listSubsId) {
            purchaseItems.add(new PurchaseItem(id, "", TYPE_IAP.SUBSCRIPTION));
        }
        initBilling(application, purchaseItems);
    }

    public void setBillingListener(BillingListener billingListener, int timeout) {
        Log.d(Tag, "setBillingListener: timeout " + timeout);
        cancelInitTimeout(); // it belongs to the previous listener
        this.billingListener = billingListener;
        if (this.isBillingAvailable) {
            Log.d(Tag, "setBillingListener: finish");
            initBillingFinishedNotified.set(true);
            mainHandler.post(() -> billingListener.onInitBillingFinished(BillingClient.BillingResponseCode.OK));
            this.isBillingInitialized = Boolean.TRUE;
            return;
        }
        // An earlier failure or timeout used up the flag for its own listener
        initBillingFinishedNotified.set(false);
        this.handler = new Handler(Looper.getMainLooper());
        Runnable runnable = () -> {
            Log.d(Tag, "setBillingListener: timeout run");
            if (initBillingFinishedNotified.compareAndSet(false, true)) {
                // FALSE, not TRUE. This path means Play did not answer in time, so setup did not
                // finish — the same outcome the onBillingSetupFinished failure branch reports, and
                // it sets FALSE. Reporting TRUE here told every caller billing was up when it was
                // not: `if (!isBillingInitialized) initBilling()` guards across the host app went
                // permanently quiet, so a connection that timed out once could never be retried
                // for the life of the process, and screens rendered "no offers" for what was
                // really a dead client. The listener still receives SERVICE_TIMEOUT either way,
                // so callers that only wait on the callback are unaffected.
                this.isBillingInitialized = Boolean.FALSE;
                billingListener.onInitBillingFinished(BillingClient.BillingResponseCode.SERVICE_TIMEOUT);
            }
        };
        this.runnable = runnable;
        this.handler.postDelayed(runnable, timeout);
    }

    public void setBillingListener(BillingListener billingListener) {
        cancelInitTimeout(); // it belongs to the previous listener
        this.billingListener = billingListener;
        if (this.isBillingAvailable) {
            initBillingFinishedNotified.set(true);
            mainHandler.post(() -> billingListener.onInitBillingFinished(BillingClient.BillingResponseCode.OK));
            this.isBillingInitialized = Boolean.TRUE;
        } else {
            initBillingFinishedNotified.set(false);
        }
    }

    private void cancelInitTimeout() {
        if (handler != null && runnable != null) {
            handler.removeCallbacks(runnable);
        }
    }

    /**
     * Fires {@link BillingListener#onInitBillingFinished(int)} on the main thread,
     * at most once per {@link #initBilling} cycle, and cancels the pending
     * setBillingListener timeout on any terminal result.
     */
    private void notifyInitBillingFinished(int responseCode) {
        // Only consume the once-flag when there is a listener to deliver to, so a
        // listener registered after an early failure is still served by its timeout.
        BillingListener listener = billingListener;
        if (listener == null) {
            return;
        }
        if (initBillingFinishedNotified.compareAndSet(false, true)) {
            cancelInitTimeout();
            mainHandler.post(() -> listener.onInitBillingFinished(responseCode));
        }
    }

    public void setPurchaseListener(PurchaseListener purchaseListener) {
        this.purchaseListener = purchaseListener;
    }

    public void setUpdatePurchaseListener(UpdatePurchaseListener listener) {
        this.updatePurchaseListener = listener;
    }

    public boolean isAvailable() {
        return isBillingAvailable && isClientReady();
    }

    /**
     * Whether the billing client can serve a request right now.
     *
     * <p>Reads the client's own state rather than {@link #isServiceConnected},
     * which is written only by {@code onBillingSetupFinished} and cleared on
     * {@code onBillingServiceDisconnected}. With
     * {@code enableAutoServiceReconnection()} the SDK restores the connection
     * without necessarily re-firing that callback, so the flag can stay
     * {@code false} for the rest of the process — which would silently disable
     * every purchase re-query, including the acknowledgment retry that keeps a
     * purchase from being auto-refunded after 3 days.</p>
     */
    private boolean isClientReady() {
        return billingClient != null && billingClient.isReady();
    }

    public Boolean getInitBillingFinish() {
        return isBillingInitialized;
    }

    /**
     * Enables debug behaviour: registers the legacy test product in
     * {@link #initBilling} and shows the dev purchase bottom sheet instead of the
     * real billing flow. A library AAR is always compiled with
     * {@code BuildConfig.DEBUG = false}, so the host app must inject its own
     * build state, e.g. {@code setDebugMode(BuildConfig.DEBUG)} before initBilling.
     *
     * @param debugMode true to enable debug behaviour.
     */
    public void setDebugMode(boolean debugMode) {
        this.debugMode = debugMode;
    }

    public void setEventConsumePurchaseTest(View view) {
        view.setOnClickListener(v -> {
            if (debugMode) {
                Log.d(Tag, "setEventConsumePurchaseTest: success");
                consumePurchase(PRODUCT_ID_TEST);
            }
        });
    }

    public void setPrice(String price) {
        this.price = price;
    }

    /**
     * @deprecated Use {@link PurchaseItem#isConsumable} per-product configuration instead.
     * Set isConsumable=true when creating PurchaseItem for consumable products.
     */
    @Deprecated
    public void setConsumePurchase(boolean consumePurchase) {
        this.consumePurchase = consumePurchase;
    }

    /**
     * Sets a listener to receive purchase history events.
     * Use this to persist purchase history in your app if needed.
     *
     * @param listener The listener to receive history events.
     */
    public void setPurchaseHistoryListener(PurchaseHistoryListener listener) {
        this.purchaseHistoryListener = listener;
    }

    /**
     * Sets a callback for server-side subscription verification.
     * This callback is used to verify subscriptions and retrieve expiry dates
     * from your backend server using Google Play Developer API.
     *
     * <p>Example:</p>
     * <pre>
     * AppPurchase.getInstance().setSubscriptionVerificationCallback((packageName, subscriptionId, purchaseToken, listener) -> {
     *     // Call your backend API
     *     yourApi.verifySubscription(packageName, subscriptionId, purchaseToken, new Callback() {
     *         public void onSuccess(long expiryTime) {
     *             SubscriptionVerificationCallback.SubscriptionDetails details =
     *                 new SubscriptionVerificationCallback.SubscriptionDetails.Builder()
     *                     .setExpiryTimeMillis(expiryTime)
     *                     .build();
     *             listener.onVerified(details);
     *         }
     *         public void onError(String error) {
     *             listener.onVerificationFailed(error);
     *         }
     *     });
     * });
     * </pre>
     *
     * @param callback The verification callback implementation.
     */
    public void setSubscriptionVerificationCallback(SubscriptionVerificationCallback callback) {
        this.subscriptionVerificationCallback = callback;
    }

    // ==================== Billing flow configuration ====================

    /**
     * Sets an obfuscated identifier for the user's in-app account, attached to
     * every subsequent billing flow.
     *
     * <p>Google uses this to detect fraudulent transactions and to let you tie a
     * purchase back to an account without exposing personal data. Google
     * recommends a one-way hash of the account id — <b>never</b> the raw email,
     * user id, or anything else that identifies the person. The value must be at
     * most 64 characters; longer values are rejected by the billing library.
     *
     * <p>Set it once after sign-in and clear it (pass {@code null}) on sign-out.
     *
     * @param obfuscatedAccountId Hashed account identifier, or null to clear.
     * @since 4.4.0
     */
    public void setObfuscatedAccountId(@Nullable String obfuscatedAccountId) {
        this.obfuscatedAccountId = obfuscatedAccountId;
    }

    /**
     * Sets an obfuscated identifier for the user's in-app profile, attached to
     * every subsequent billing flow.
     *
     * <p>Only relevant when a single account can hold multiple profiles (e.g. a
     * family plan with per-member entitlements). Same rules as
     * {@link #setObfuscatedAccountId(String)}: hashed, non-identifying, max 64
     * characters.
     *
     * @param obfuscatedProfileId Hashed profile identifier, or null to clear.
     * @since 4.4.0
     */
    public void setObfuscatedProfileId(@Nullable String obfuscatedProfileId) {
        this.obfuscatedProfileId = obfuscatedProfileId;
    }

    /**
     * Declares whether the prices shown to this user were personalized using
     * automated decision-making.
     *
     * <p>This is a legal disclosure requirement in the EU: if your app varies
     * prices per user, Play must display a personalized-pricing notice in the
     * purchase sheet. Leave this {@code false} — the default — when everyone sees
     * the same Play Console prices, which is the normal case.
     *
     * @param offerPersonalized true when prices are personalized for this user.
     * @since 4.4.0
     */
    public void setOfferPersonalized(boolean offerPersonalized) {
        this.offerPersonalized = offerPersonalized;
    }

    // ==================== Product details diagnostics ====================

    /**
     * Registers a listener for product-details query results, including the
     * products Play could not return.
     *
     * <p>Set this before {@link #initBilling} to diagnose an empty paywall: the
     * listener reports each queried product type, what loaded, and what did not.
     *
     * @param listener The listener, or null to clear.
     * @since 4.4.0
     */
    public void setProductDetailsListener(@Nullable ProductDetailsListener listener) {
        this.productDetailsListener = listener;
    }

    /**
     * Returns the products Play declined to return details for during the most
     * recent query of each type.
     *
     * <p>A product lands here when its id does not exist, when it is inactive in
     * Play Console, or when the signed-in account cannot see the release track.
     * Check {@link UnfetchedProduct#getStatusCode()} for the reason.
     *
     * @return Unfetched products, never {@code null}.
     * @since 4.4.0
     */
    @NonNull
    public List<UnfetchedProduct> getUnfetchedProducts() {
        return new ArrayList<>(unfetchedProducts.values());
    }

    /**
     * Whether Play returned details for the given product id.
     *
     * <p>Prices and offers are only available once this is {@code true}. Use it to
     * decide between rendering a paywall and rendering a retry state.
     *
     * @param productId Play product id.
     * @return true when the product's details are loaded.
     * @since 4.4.0
     */
    public boolean isProductDetailsLoaded(String productId) {
        return productDetailsMap.containsKey(productId);
    }

    /**
     * Whether every product passed to {@link #initBilling} has loaded details.
     *
     * @return true when the paywall has complete pricing data.
     * @since 4.4.0
     */
    public boolean areAllProductDetailsLoaded() {
        for (String id : inAppProductIdList) {
            if (!productDetailsMap.containsKey(id)) return false;
        }
        for (String id : subProductIdList) {
            if (!productDetailsMap.containsKey(id)) return false;
        }
        return true;
    }

    // ==================== Errors, pending purchases, country ====================

    /**
     * Sets the listener for billing errors with their codes and for pending purchases.
     *
     * @param listener the listener, or null to remove it.
     * @since 4.4.19
     */
    public void setBillingEventListener(@Nullable BillingEventListener listener) {
        this.billingEventListener = listener;
    }

    /**
     * Purchases the user started but has not paid for yet. They grant nothing; use this to show
     * "waiting for payment" instead of offering the product again.
     *
     * @return a snapshot, never null.
     * @since 4.4.19
     */
    @NonNull
    public List<PurchaseResult> getPendingPurchases() {
        return new ArrayList<>(pendingPurchases.values());
    }

    /**
     * Whether a purchase of this product is waiting for payment.
     *
     * @since 4.4.19
     */
    public boolean hasPendingPurchase(String productId) {
        for (PurchaseResult pending : pendingPurchases.values()) {
            if (pending.containsProduct(productId)) return true;
        }
        return false;
    }

    /**
     * Asks Play for the user's billing country, for example to choose which offers or legal
     * texts to show. Play's rules allow using it only for that, not for tracking.
     *
     * @param listener receives the country code, or null if Play is unavailable.
     * @since 4.4.19
     */
    public void getBillingCountry(@NonNull BillingCountryListener listener) {
        if (!isClientReady()) {
            Log.e(Tag, "getBillingCountry: billing client not ready");
            mainHandler.post(() -> listener.onBillingCountry(null));
            return;
        }
        billingClient.getBillingConfigAsync(GetBillingConfigParams.newBuilder().build(), (result, config) -> {
            boolean ok = result.getResponseCode() == BillingClient.BillingResponseCode.OK && config != null;
            if (!ok) Log.e(Tag, "getBillingCountry failed: " + result.getDebugMessage());
            String country = ok ? config.getCountryCode() : null;
            mainHandler.post(() -> listener.onBillingCountry(country));
        });
    }

    /**
     * Whether the user's Play Store supports a feature.
     *
     * @param feature a {@link BillingClient.FeatureType}.
     * @return false also when billing is not connected.
     * @since 4.4.19
     */
    public boolean isFeatureSupported(@NonNull String feature) {
        return isClientReady()
                && billingClient.isFeatureSupported(feature).getResponseCode() == BillingClient.BillingResponseCode.OK;
    }

    private void reportError(BillingError.Operation operation, BillingResult result, @Nullable String productId) {
        BillingError error = BillingError.from(operation, result, productId);
        mainHandler.post(() -> {
            if (billingEventListener != null) billingEventListener.onBillingError(error);
        });
    }

    private void reportFlowError(BillingResult result) {
        if (flowErrorReported.compareAndSet(false, true)) {
            reportError(BillingError.Operation.PURCHASE, result, currentProductId);
        }
    }

    private PurchaseResult toPendingResult(Purchase purchase, String productType) {
        PurchaseResult result = PurchaseResult.fromPurchase(purchase);
        result.setProductType(productType);
        return result;
    }

    /** Replaces the pending purchases of one product type with what Play just answered. */
    private void updatePendingPurchases(List<Purchase> purchases, String productType) {
        Map<String, PurchaseResult> pending = new HashMap<>();
        for (Purchase purchase : purchases) {
            if (purchase.getPurchaseState() == Purchase.PurchaseState.PENDING) {
                pending.put(purchase.getPurchaseToken(), toPendingResult(purchase, productType));
            }
        }
        for (Map.Entry<String, PurchaseResult> known : pendingPurchases.entrySet()) {
            if (productType.equals(known.getValue().getProductType()) && !pending.containsKey(known.getKey())) {
                pendingPurchases.remove(known.getKey());
            }
        }
        pendingPurchases.putAll(pending);
    }

    // ==================== Managing a subscription ====================

    /**
     * What the user can do with a subscription without leaving the app, such as cancelling it
     * or undoing a cancellation. Show a button only for the actions in this set.
     *
     * <p>Empty on Play Store versions and devices without support, and for prepaid plans. Offer
     * {@link #openSubscriptionCenter(Activity, String)} then.
     *
     * @since 4.4.19
     */
    @NonNull
    public Set<SubscriptionManagementAction> getSubscriptionActions(String subscriptionId) {
        PurchaseResult subscription = getSubscription(subscriptionId);
        return subscription == null
                ? Collections.<SubscriptionManagementAction>emptySet()
                : subscription.getAvailableManagementActions();
    }

    /**
     * Opens Play's in-app screen for one action on a subscription.
     *
     * <p>Falls back to {@link #openSubscriptionCenter(Activity, String)} when Play cannot show
     * it, so a "Cancel subscription" button always leads somewhere. After a change this class
     * re-reads the subscription; {@link PurchaseListener#onProductPurchased} is not called,
     * since nothing new was bought. A cancelled subscription stays active until it expires.
     *
     * @param activity       the foreground activity.
     * @param subscriptionId an owned subscription.
     * @param action         one of {@link #getSubscriptionActions(String)}.
     * @param listener       optional outcome. Gets FEATURE_NOT_SUPPORTED on the fallback.
     * @return false when nothing was opened: the subscription is not owned or the activity is gone.
     * @since 4.4.19
     */
    public boolean manageSubscription(Activity activity, String subscriptionId,
                                      @NonNull SubscriptionManagementAction action,
                                      @Nullable ManageSubscriptionListener listener) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            Log.e(Tag, "manageSubscription: invalid activity");
            return false;
        }
        PurchaseResult subscription = getSubscription(subscriptionId);
        if (subscription == null) {
            Log.e(Tag, "manageSubscription: not owned: " + subscriptionId);
            return false;
        }
        // With add-ons the action applies to the whole purchase, named by its base item
        String baseProductId = subscription.getFirstProductId();
        if (!isClientReady() || !subscription.getAvailableManagementActions().contains(action)) {
            return openCenterInstead(activity, baseProductId, listener);
        }
        SubscriptionManagementActionFlowParams params = SubscriptionManagementActionFlowParams.newBuilder()
                .setSubscriptionManagementAction(action)
                .setProductId(baseProductId)
                .setPurchaseToken(subscription.getPurchaseToken())
                .build();
        billingClient.launchSubscriptionManagementActionFlow(activity, params, response -> {
            int code = response.getBillingResult().getResponseCode();
            Log.d(Tag, "manageSubscription " + action + ": code " + code);
            if (code == BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED) {
                mainHandler.post(() -> openCenterInstead(activity, baseProductId, listener));
                return;
            }
            // USER_CANCELED too: Play answers that when what this app knew was out of date
            updatePurchaseStatus(() -> {
                if (listener != null) {
                    mainHandler.post(() -> listener.onManageSubscriptionFinished(code));
                }
            });
        });
        return true;
    }

    private boolean openCenterInstead(Activity activity, String productId,
                                      @Nullable ManageSubscriptionListener listener) {
        boolean opened = openSubscriptionCenter(activity, productId);
        if (listener != null) {
            mainHandler.post(() -> listener.onManageSubscriptionFinished(
                    BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED));
        }
        return opened;
    }

    /**
     * Opens the Play Store page where the user manages subscriptions. Works on every device
     * with a Play Store or a browser.
     *
     * @param activity       the foreground activity.
     * @param subscriptionId the subscription to show, or null for the list of all of them.
     * @return false when it could not be opened.
     * @since 4.4.19
     */
    public boolean openSubscriptionCenter(Activity activity, @Nullable String subscriptionId) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }
        Uri uri = Uri.parse(SUBSCRIPTION_CENTER_URL);
        if (subscriptionId != null && !subscriptionId.isEmpty()) {
            uri = uri.buildUpon()
                    .appendQueryParameter("sku", subscriptionId)
                    .appendQueryParameter("package", activity.getPackageName())
                    .build();
        }
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, uri));
            return true;
        } catch (ActivityNotFoundException e) {
            Log.e(Tag, "openSubscriptionCenter: nothing can open " + uri);
            return false;
        }
    }

    // ==================== Play in-app messaging ====================

    /**
     * Shows Google Play's in-app messages for the current user, if any apply.
     *
     * <p>The main use is recovering subscriptions whose payment was declined:
     * rather than silently losing the subscriber, Play displays a fix-your-payment
     * flow inside your app. Google recommends calling this on every foreground
     * entry into the app for apps that sell subscriptions.
     *
     * <p>When the user recovers a purchase, this class refreshes its own state
     * before invoking {@link InAppMessageListener#onSubscriptionRecovered(String)},
     * so {@link #isPurchased()} is already correct by the time the callback runs.
     *
     * @param activity The foreground activity to host the message.
     * @param listener Optional callback for the outcome.
     * @since 4.4.0
     */
    public void showInAppMessages(Activity activity, @Nullable InAppMessageListener listener) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            Log.e(Tag, "showInAppMessages: invalid activity");
            return;
        }
        if (billingClient == null || !billingClient.isReady()) {
            Log.e(Tag, "showInAppMessages: billing client not ready");
            return;
        }
        InAppMessageParams params = InAppMessageParams.newBuilder()
                .addAllInAppMessageCategoriesToShow()
                .build();
        billingClient.showInAppMessages(activity, params, inAppMessageResult -> {
            int responseCode = inAppMessageResult.getResponseCode();
            String token = inAppMessageResult.getPurchaseToken();
            if (responseCode == InAppMessageResult.InAppMessageResponseCode.SUBSCRIPTION_STATUS_UPDATED
                    && token != null) {
                Log.d(Tag, "In-app message recovered a subscription");
                // The subscription is active again; refresh before telling the app.
                updatePurchaseStatus(() -> {
                    if (listener != null) {
                        mainHandler.post(() -> listener.onSubscriptionRecovered(token));
                    }
                });
            } else {
                Log.d(Tag, "In-app message: no action needed (code " + responseCode + ")");
                if (listener != null) {
                    mainHandler.post(listener::onNoActionNeeded);
                }
            }
        });
    }

    /**
     * Checks if a product is configured as consumable.
     *
     * @param productId The product ID to check.
     * @return true if the product is consumable, false otherwise.
     */
    private boolean isProductConsumable(String productId) {
        if (purchaseItemList == null) return consumePurchase; // fallback to legacy
        for (PurchaseItem item : purchaseItemList) {
            if (productId.equals(item.itemId)) {
                return item.isConsumable;
            }
        }
        return consumePurchase; // fallback to legacy global setting
    }

    public void setOldPrice(String oldPrice) {
        this.oldPrice = oldPrice;
    }

    public List<PurchaseResult> getOwnerIdSubs() {
        return usableSubscriptions();
    }

    public List<String> getOwnerIdInapps() {
        return stringList;
    }

    public void setPurchase(boolean purchase) {
        this.isPurchased = purchase;
    }

    /**
     * Checks if user has any active purchase that should disable ads.
     * This includes:
     * - Active subscriptions
     * - Lifetime premium purchases
     * - Remove ads purchases
     *
     * Note: Consumable and feature unlock purchases do NOT affect this result.
     *
     * @return true if user has an ad-disabling purchase, false otherwise.
     */
    public boolean isPurchased() {
        // Check subscriptions. An account-hold subscription is deliberately NOT
        // counted: getSubscriptionState() reports ON_HOLD and isSubscriptionActive()
        // returns false for it, so counting it here would leave the user with no
        // premium features AND no ads - monetized by neither path. Use
        // hasSubscriptionOnHold() + showInAppMessages() to prompt a payment fix.
        for (PurchaseResult result : purchaseResultList) {
            if (!result.isSuspended()) {
                return true;
            }
        }
        // Check for ad-disabling INAPP purchases only
        for (String productId : stringList) {
            PurchaseItem item = getPurchaseItem(productId);
            if (item != null && item.shouldDisableAds()) {
                return true;
            }
            // Fallback for items not in list - check if not consumable
            if (item == null && !isProductConsumable(productId)) {
                return true;
            }
        }
        // Fallback to manual flag
        return isPurchased;
    }

    public boolean isPurchased(Context context) {
        return isPurchased();
    }

    /**
     * Checks if a specific product is currently owned (purchased and not consumed).
     *
     * @param productId The product ID to check.
     * @return true if the product is owned, false otherwise.
     */
    public boolean isProductOwned(String productId) {
        // Check INAPP purchases
        if (stringList.contains(productId)) {
            return true;
        }
        // Check subscriptions
        for (PurchaseResult result : usableSubscriptions()) {
            if (result.getProductId().contains(productId)) {
                return true;
            }
        }
        return false;
    }

    public String getIdPurchased() {
        return idPurchased != null ? idPurchased : "";
    }

    public void verifyPurchased(boolean isCallback) {
        if (!isClientReady()) {
            Log.e(Tag, "Billing client not connected. Cannot verify purchases.");
            if (isCallback) {
                notifyInitBillingFinished(BillingClient.BillingResponseCode.SERVICE_DISCONNECTED);
            }
            return;
        }
        AtomicInteger pendingQueries = new AtomicInteger(2);
        billingClient.queryPurchasesAsync(
                QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
                (billingResult, list) -> {
                    Log.d(Tag, "verifyPurchased INAPP code: " + billingResult.getResponseCode() + " === size: " + list.size());
                    if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                        updatePendingPurchases(list, BillingClient.ProductType.INAPP);
                        List<String> ownedInApp = new ArrayList<>();
                        for (Purchase purchase : list) {
                            // Only PURCHASED grants entitlement; PENDING is not paid yet.
                            if (purchase.getPurchaseState() != Purchase.PurchaseState.PURCHASED) {
                                continue;
                            }
                            // Acknowledge before matching against the configured ids: Play
                            // auto-refunds ANY purchase left unacknowledged for 3 days,
                            // including ids this build does not list (promo codes, products
                            // dropped from a newer release, a Console id typo).
                            acknowledgePurchaseIfNeeded(purchase);
                            for (String productId : inAppProductIdList) {
                                if (purchase.getProducts().contains(productId)) {
                                    Log.d(Tag, "verifyPurchased INAPP: true");
                                    if (!ownedInApp.contains(productId)) {
                                        ownedInApp.add(productId);
                                    }
                                    idPurchased = productId;
                                }
                            }
                        }
                        applyOwnedInApp(ownedInApp);
                    }
                    if (pendingQueries.decrementAndGet() == 0 && isCallback) {
                        notifyInitBillingFinished(billingResult.getResponseCode());
                    }
                }
        );
        billingClient.queryPurchasesAsync(
                purchasesQuery(BillingClient.ProductType.SUBS),
                (billingResult, list) -> {
                    Log.d(Tag, "verifyPurchased SUBS code: " + billingResult.getResponseCode() + " === size: " + list.size());
                    if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                        updatePendingPurchases(list, BillingClient.ProductType.SUBS);
                        List<PurchaseResult> ownedSubs = new ArrayList<>();
                        for (Purchase purchase : list) {
                            if (purchase.getPurchaseState() != Purchase.PurchaseState.PURCHASED) {
                                continue;
                            }
                            // See the INAPP branch: acknowledgment must not depend on the
                            // purchase matching a configured product id.
                            acknowledgePurchaseIfNeeded(purchase);
                            for (String productId : subProductIdList) {
                                if (purchase.getProducts().contains(productId)) {
                                    Log.d(Tag, "verifyPurchased SUBS: true");
                                    addOwnedSubscription(ownedSubs, toSubsPurchaseResult(purchase), productId);
                                    if (!purchase.isSuspended()) idPurchased = productId;
                                }
                            }
                        }
                        applyOwnedSubs(ownedSubs);
                    }
                    if (pendingQueries.decrementAndGet() == 0 && isCallback) {
                        notifyInitBillingFinished(billingResult.getResponseCode());
                    }
                }
        );
    }

    /**
     * Acknowledges a PURCHASED purchase that is not acknowledged yet. Restored
     * purchases must be acknowledged too: Google Play auto-refunds purchases that
     * stay unacknowledged for 3 days.
     *
     * @param purchase The purchase to acknowledge if needed.
     */
    private void acknowledgePurchaseIfNeeded(Purchase purchase) {
        if (purchase.getPurchaseState() != Purchase.PurchaseState.PURCHASED || purchase.isAcknowledged()) {
            return;
        }
        AcknowledgePurchaseParams acknowledgePurchaseParams = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchase.getPurchaseToken())
                .build();
        billingClient.acknowledgePurchase(acknowledgePurchaseParams, billingResult -> {
            if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                Log.d(Tag, "Restored purchase acknowledged: " + purchase.getProducts());
                acknowledgedTokens.add(purchase.getPurchaseToken());
                // Without this the stored entry reads as EXPIRED until the next query
                PurchaseResult stored = findSubscriptionByToken(purchase.getPurchaseToken());
                if (stored != null) stored.setAcknowledged(true);
            } else {
                // Retried automatically on the next verify/refresh cycle.
                Log.e(Tag, "Failed to acknowledge restored purchase: " + billingResult.getDebugMessage());
            }
        });
    }

    /** Play leaves subscriptions in account hold out of the answer unless asked for them. */
    private static QueryPurchasesParams purchasesQuery(String productType) {
        QueryPurchasesParams.Builder params = QueryPurchasesParams.newBuilder().setProductType(productType);
        if (BillingClient.ProductType.SUBS.equals(productType)) {
            params.includeSuspendedSubscriptions(true);
        }
        return params.build();
    }

    /** Owned subscriptions the user may use now, so without those in account hold. */
    private List<PurchaseResult> usableSubscriptions() {
        List<PurchaseResult> usable = new ArrayList<>();
        for (PurchaseResult result : purchaseResultList) {
            if (!result.isSuspended()) {
                usable.add(result);
            }
        }
        return usable;
    }

    private PurchaseResult toSubsPurchaseResult(Purchase purchase) {
        // fromPurchase() captures everything the legacy constructor did, plus the
        // signature, account identifiers, account-hold flag and any pending plan
        // change — all of which subscription-state reporting depends on.
        PurchaseResult purchaseResult = PurchaseResult.fromPurchase(purchase);
        // Required for isSubscription()/getSubscriptionState() to report correctly.
        purchaseResult.setProductType(BillingClient.ProductType.SUBS);
        if (acknowledgedTokens.contains(purchase.getPurchaseToken())) {
            purchaseResult.setAcknowledged(true);
        }
        return purchaseResult;
    }

    private void addOwnedSubscription(List<PurchaseResult> ownedSubs, PurchaseResult purchaseResult, String id) {
        for (PurchaseResult next : ownedSubs) {
            if (next.getProductId().contains(id)) {
                // Resubscribing leaves the held subscription next to the new one
                if (next.isSuspended() && !purchaseResult.isSuspended()) {
                    ownedSubs.remove(next);
                    break;
                }
                return;
            }
        }
        ownedSubs.add(purchaseResult);
    }

    // Replaces the owned-product snapshot for one product type and recomputes the
    // global purchased flag, so refunded/expired purchases stop disabling ads.
    private void applyOwnedInApp(List<String> ownedInApp) {
        stringList.clear();
        stringList.addAll(ownedInApp);
        recomputePurchasedState();
    }

    private void applyOwnedSubs(List<PurchaseResult> ownedSubs) {
        for (PurchaseResult fresh : ownedSubs) {
            // Play does not send the expiry; keep the one the app's server verified. Once it
            // has passed it is no longer known: the subscription may have renewed.
            PurchaseResult known = findSubscriptionByToken(fresh.getPurchaseToken());
            if (known != null && known.getExpiryTime() > System.currentTimeMillis()) {
                fresh.setExpiryTime(known.getExpiryTime());
            }
        }
        purchaseResultList.clear();
        purchaseResultList.addAll(ownedSubs);
        recomputePurchasedState();
    }

    @Nullable
    private PurchaseResult findSubscriptionByToken(String purchaseToken) {
        for (PurchaseResult result : purchaseResultList) {
            if (purchaseToken != null && purchaseToken.equals(result.getPurchaseToken())) {
                return result;
            }
        }
        return null;
    }

    private void recomputePurchasedState() {
        // Mirror isPurchased(): an account-hold subscription does not grant entitlement.
        boolean owned = false;
        for (PurchaseResult result : purchaseResultList) {
            if (!result.isSuspended()) {
                owned = true;
                break;
            }
        }
        if (!owned) {
            for (String productId : stringList) {
                // Consumables do not disable ads / grant premium.
                if (!isProductConsumable(productId)) {
                    owned = true;
                    break;
                }
            }
        }
        isPurchased = owned;
        if (!owned) {
            idPurchased = "";
        }
    }

    public void updatePurchaseStatus() {
        updatePurchaseStatus(null);
    }

    /** @param onDone runs once both purchase queries are answered, or at once if they cannot run. */
    private void updatePurchaseStatus(@Nullable Runnable onDone) {
        if (!isClientReady()) {
            Log.e(Tag, "Billing client not connected. Cannot update purchase status.");
            if (onDone != null) onDone.run();
            return;
        }
        AtomicInteger pendingQueries = new AtomicInteger(2);
        billingClient.queryPurchasesAsync(
                QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
                (billingResult, list) -> {
                    if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                        updatePendingPurchases(list, BillingClient.ProductType.INAPP);
                        List<String> ownedInApp = new ArrayList<>();
                        for (Purchase purchase : list) {
                            if (purchase.getPurchaseState() != Purchase.PurchaseState.PURCHASED) {
                                continue;
                            }
                            // Unconditional: an unacknowledged purchase is auto-refunded
                            // after 3 days whether or not this build lists its product id.
                            acknowledgePurchaseIfNeeded(purchase);
                            for (String productId : inAppProductIdList) {
                                if (purchase.getProducts().contains(productId)) {
                                    if (!ownedInApp.contains(productId)) {
                                        ownedInApp.add(productId);
                                    }
                                    idPurchased = productId;
                                }
                            }
                        }
                        applyOwnedInApp(ownedInApp);
                    }
                    if (pendingQueries.decrementAndGet() == 0) {
                        notifyUpdateFinished();
                        if (onDone != null) onDone.run();
                    }
                }
        );
        billingClient.queryPurchasesAsync(
                purchasesQuery(BillingClient.ProductType.SUBS),
                (billingResult, list) -> {
                    if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                        updatePendingPurchases(list, BillingClient.ProductType.SUBS);
                        List<PurchaseResult> ownedSubs = new ArrayList<>();
                        for (Purchase purchase : list) {
                            if (purchase.getPurchaseState() != Purchase.PurchaseState.PURCHASED) {
                                continue;
                            }
                            acknowledgePurchaseIfNeeded(purchase);
                            for (String productId : subProductIdList) {
                                if (purchase.getProducts().contains(productId)) {
                                    addOwnedSubscription(ownedSubs, toSubsPurchaseResult(purchase), productId);
                                    if (!purchase.isSuspended()) idPurchased = productId;
                                }
                            }
                        }
                        applyOwnedSubs(ownedSubs);
                    }
                    if (pendingQueries.decrementAndGet() == 0) {
                        notifyUpdateFinished();
                        if (onDone != null) onDone.run();
                    }
                }
        );
    }

    private void notifyProductDetailsLoaded(String productType, List<ProductDetails> loaded,
                                            List<UnfetchedProduct> unfetched) {
        if (productDetailsListener == null) {
            return;
        }
        List<ProductDetails> loadedCopy = new ArrayList<>(loaded);
        List<UnfetchedProduct> unfetchedCopy = new ArrayList<>(unfetched);
        mainHandler.post(() -> {
            if (productDetailsListener != null) {
                productDetailsListener.onProductDetailsLoaded(productType, loadedCopy, unfetchedCopy);
            }
        });
    }

    private void notifyProductDetailsFailed(String productType, int responseCode, String debugMessage) {
        if (productDetailsListener == null) {
            return;
        }
        mainHandler.post(() -> {
            if (productDetailsListener != null) {
                productDetailsListener.onProductDetailsFailed(productType, responseCode, debugMessage);
            }
        });
    }

    private void notifyUpdateFinished() {
        if (updatePurchaseListener != null) {
            mainHandler.post(() -> {
                if (updatePurchaseListener != null) {
                    updatePurchaseListener.onUpdateFinished();
                }
            });
        }
    }

    @Deprecated
    public void purchase(Activity activity) {
        if (currentProductId == null || currentProductId.isEmpty()) {
            Log.e(Tag, "Purchase false: productId null");
            Toast.makeText(activity, "Product id must not be empty!", Toast.LENGTH_SHORT).show();
            return;
        }
        purchase(activity, currentProductId);
    }

    /**
     * Launches the purchase flow for a product, letting the library pick the
     * offer (the configured trial offer if any, otherwise Play's last offer).
     *
     * @see #purchase(Activity, String, String) to buy one specific offer.
     */
    public String purchase(Activity activity, String productId) {
        return purchase(activity, productId, null);
    }

    /**
     * Launches the purchase flow for one <b>specific</b> offer of a product.
     *
     * <p>Use this when the paywall shows more than one offer for the same product
     * — a full price alongside a launch discount, or several subscription base
     * plans — and must buy exactly the one the user tapped. Pass the token from
     * {@link OfferInfo#getOfferToken()} or {@link OneTimeOfferInfo#getOfferToken()}.
     *
     * <p>When {@code offerToken} is null this behaves exactly like
     * {@link #purchase(Activity, String)}.
     *
     * @param activity   the launching activity; must not be finishing.
     * @param productId  Play product id.
     * @param offerToken offer token to buy, or null to let the library choose.
     * @return a human-readable result string; {@code "Billing flow started"} on success.
     * @since 4.4.0
     */
    public String purchase(Activity activity, String productId, @Nullable String offerToken) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            Log.e(Tag, "Invalid activity context");
            notifyListener("Invalid activity");
            return "Invalid activity";
        }
        if (productDetailsMap == null || productDetailsMap.isEmpty()) {
            Log.e(Tag, "Product details not initialized");
            refreshProductDetails();
            notifyListener("Billing not initialized");
            return "Billing not initialized";
        }
        ProductDetails productDetails = productDetailsMap.get(productId);
        // Show the dev bottom sheet before the null check so it works even when the
        // product is not configured in Play (the typical dev/test case)
        if (debugMode) {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
                new PurchaseDevBottomSheet(
                        TYPE_IAP.PURCHASE,
                        productDetails,
                        activity,
                        purchaseListener,
                        productId
                ).show();
            }
            return "Debug purchase simulated";
        }
        if (productDetails == null) {
            Log.e(Tag, "Product details not found: " + productId);
            notifyListener("Product not found");
            return "Product not found";
        }
        if (billingClient == null || !billingClient.isReady()) {
            Log.e(Tag, "BillingClient not ready");
            notifyListener("Billing client not ready");
            return "Billing client not ready";
        }
        this.currentProductId = productId;
        this.currentTypeIAP = TYPE_IAP.PURCHASE;
        String resolvedToken = offerToken;
        if (resolvedToken == null || resolvedToken.isEmpty()) {
            if (productDetails.getProductType().equals(BillingClient.ProductType.SUBS)) {
                List<ProductDetails.SubscriptionOfferDetails> offers = productDetails.getSubscriptionOfferDetails();
                if (offers != null && !offers.isEmpty()) {
                    resolvedToken = findBestOfferToken(productId, offers);
                } else {
                    Log.e(Tag, "No subscription offer details found for product: " + productId);
                    notifyListener("No available offers");
                    return "No subscription offers available";
                }
            } else {
                ProductDetails.OneTimePurchaseOfferDetails oneTimeOffer = productDetails.getOneTimePurchaseOfferDetails();
                if (oneTimeOffer != null) {
                    resolvedToken = oneTimeOffer.getOfferToken();
                } else {
                    Log.e(Tag, "No one-time purchase offer details found for product: " + productId);
                    notifyListener("No purchase offer available");
                    return "No purchase offer available";
                }
            }
        }
        return launchFlow(activity, Collections.singletonList(productParams(productDetails, resolvedToken)), null);
    }

    /**
     * Launches the purchase flow for the exact one-time offer described by
     * {@code offer}.
     *
     * @param activity the launching activity; must not be finishing.
     * @param offer    an offer obtained from {@link #getOneTimeOffers(String)}.
     * @return a human-readable result string; {@code "Billing flow started"} on success.
     * @since 4.4.0
     */
    public String purchase(Activity activity, @NonNull OneTimeOfferInfo offer) {
        return purchase(activity, offer.getProductId(), offer.getOfferToken());
    }

    /**
     * Subscribes to a product, letting the library pick the offer (the offer
     * whose id matches {@link PurchaseItem#trialId} if configured, otherwise
     * Play's last offer).
     *
     * @see #subscribe(Activity, String, String) to subscribe to one specific offer.
     */
    public String subscribe(Activity activity, String subsId) {
        return subscribe(activity, subsId, (String) null);
    }

    /**
     * Subscribes to one <b>specific</b> offer of a subscription product.
     *
     * <p>This is the method a multi-offer paywall needs. A single subscription
     * product routinely carries several offers — a base plan, a 7-day free trial,
     * a 50%-off introductory offer — and Play returns only the ones the user is
     * actually eligible for. Enumerate them with {@link #getOffers(String)},
     * render them, then pass the token of the one the user chose.
     *
     * <p>When {@code offerToken} is null this behaves exactly like
     * {@link #subscribe(Activity, String)}.
     *
     * @param activity   the launching activity; must not be finishing.
     * @param subsId     subscription product id.
     * @param offerToken offer token from {@link OfferInfo#getOfferToken()}, or
     *                   null to let the library choose.
     * @return a human-readable result string; {@code "Billing flow started"} on success.
     * @since 4.4.0
     */
    public String subscribe(Activity activity, String subsId, @Nullable String offerToken) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            Log.e(Tag, "Invalid activity context");
            notifyListener("Invalid activity");
            return "Invalid activity context";
        }
        if (subProductDetailsMap == null || subProductDetailsMap.isEmpty()) {
            Log.e(Tag, "Subscription products not initialized");
            refreshProductDetails();
            notifyListener("Billing not initialized");
            return "Billing not initialized";
        }
        ProductDetails productDetails = subProductDetailsMap.get(subsId);
        // Show the dev bottom sheet before the null check so it works even when the
        // subscription is not configured in Play (the typical dev/test case)
        if (debugMode) {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
                new PurchaseDevBottomSheet(
                        TYPE_IAP.SUBSCRIPTION,
                        productDetails,
                        activity,
                        purchaseListener,
                        subsId
                ).show();
            }
            return "Debug subscription simulated";
        }
        if (productDetails == null) {
            Log.e(Tag, "Subscription not found: " + subsId);
            notifyListener("Subscription not available");
            return "Invalid subscription ID";
        }
        if (billingClient == null || !billingClient.isReady()) {
            Log.e(Tag, "BillingClient not ready");
            notifyListener("Billing service unavailable");
            return "Billing service unavailable";
        }
        String resolvedToken = offerToken;
        if (resolvedToken == null || resolvedToken.isEmpty()) {
            List<ProductDetails.SubscriptionOfferDetails> offers = productDetails.getSubscriptionOfferDetails();
            if (offers == null || offers.isEmpty()) {
                Log.e(Tag, "No subscription offers found");
                notifyListener("No available offers");
                return "No subscription offers available";
            }
            resolvedToken = findBestOfferToken(subsId, offers);
        }
        this.currentProductId = subsId;
        this.currentTypeIAP = TYPE_IAP.SUBSCRIPTION;
        return launchFlow(activity, Collections.singletonList(productParams(productDetails, resolvedToken)), null);
    }

    /**
     * Subscribes to the exact offer described by {@code offer}.
     *
     * @param activity the launching activity; must not be finishing.
     * @param offer    an offer obtained from {@link #getOffers(String)}.
     * @return a human-readable result string; {@code "Billing flow started"} on success.
     * @since 4.4.0
     */
    public String subscribe(Activity activity, @NonNull OfferInfo offer) {
        return subscribe(activity, offer.getProductId(), offer.getOfferToken());
    }

    /**
     * Subscribes to a base subscription together with add-ons, paid as one purchase.
     *
     * <p>Play's rules, checked here where possible: every product appears once, all offers are
     * auto-renewing with the same billing period, and there are at most 50. Play does not offer
     * this in South Korea.
     *
     * <p>{@link PurchaseListener#onProductPurchased} is called once for the purchase; its JSON
     * lists every product. {@link #isSubscribed(String)} is true for each of them.
     *
     * @param activity the launching activity.
     * @param base     the main subscription.
     * @param addOns   the subscriptions added to it.
     * @return a human-readable result string; {@code "Billing flow started"} on success.
     * @since 4.4.19
     */
    public String subscribeWithAddOns(Activity activity, @NonNull OfferInfo base, @NonNull List<OfferInfo> addOns) {
        List<OfferInfo> offers = new ArrayList<>();
        offers.add(base);
        offers.addAll(addOns);
        if (offers.size() > MAX_SUBSCRIPTION_ITEMS) {
            return rejectFlow("Too many products");
        }
        List<String> productIds = new ArrayList<>();
        List<String> offerTokens = new ArrayList<>();
        for (OfferInfo offer : offers) {
            if (offer.isPrepaid()) {
                return rejectFlow("Prepaid plans cannot be combined");
            }
            if (base.getBillingPeriod() == null || !base.getBillingPeriod().equals(offer.getBillingPeriod())) {
                return rejectFlow("Billing periods differ");
            }
            productIds.add(offer.getProductId());
            offerTokens.add(offer.getOfferToken());
        }
        return launchTogether(activity, subProductDetailsMap, productIds, offerTokens, TYPE_IAP.SUBSCRIPTION);
    }

    /**
     * Buys several one-time products as one purchase.
     *
     * <p>Play does not allow rentals or pre-orders in a bundle, and refunds only the whole
     * purchase. Do not bundle consumables with permanent products: consuming one consumes the
     * purchase, and with it every product in it.
     *
     * @param activity the launching activity.
     * @param offers   offers of different products, from {@link #getOneTimeOffers(String)}.
     * @return a human-readable result string; {@code "Billing flow started"} on success.
     * @since 4.4.19
     */
    public String purchaseTogether(Activity activity, @NonNull List<OneTimeOfferInfo> offers) {
        List<String> productIds = new ArrayList<>();
        List<String> offerTokens = new ArrayList<>();
        int consumables = 0;
        for (OneTimeOfferInfo offer : offers) {
            if (offer.isRental() || offer.isPreorder()) {
                return rejectFlow("Rentals and pre-orders cannot be combined");
            }
            if (isProductConsumable(offer.getProductId())) consumables++;
            productIds.add(offer.getProductId());
            offerTokens.add(offer.getOfferToken());
        }
        if (consumables != 0 && consumables != offers.size()) {
            return rejectFlow("Consumable and permanent products cannot be combined");
        }
        return launchTogether(activity, inAppProductDetailsMap, productIds, offerTokens, TYPE_IAP.PURCHASE);
    }

    private String rejectFlow(String message) {
        Log.e(Tag, message);
        notifyListener(message);
        return message;
    }

    private String launchTogether(Activity activity, Map<String, ProductDetails> detailsMap,
                                  List<String> productIds, List<String> offerTokens, int typeIap) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return rejectFlow("Invalid activity");
        }
        if (productIds.isEmpty()) {
            return rejectFlow("No products to buy");
        }
        if (new HashSet<>(productIds).size() != productIds.size()) {
            return rejectFlow("Each product can be added once");
        }
        if (debugMode) {
            new PurchaseDevBottomSheet(typeIap, detailsMap.get(productIds.get(0)), activity, purchaseListener,
                    productIds.get(0)).show();
            return "Debug purchase simulated";
        }
        List<BillingFlowParams.ProductDetailsParams> products = new ArrayList<>();
        for (int i = 0; i < productIds.size(); i++) {
            ProductDetails details = detailsMap.get(productIds.get(i));
            if (details == null) {
                return rejectFlow("Product not found");
            }
            products.add(productParams(details, offerTokens.get(i)));
        }
        if (!isClientReady()) {
            return rejectFlow("Billing client not ready");
        }
        this.currentProductId = productIds.get(0);
        this.currentTypeIAP = typeIap;
        return launchFlow(activity, products, null);
    }

    private static BillingFlowParams.ProductDetailsParams productParams(ProductDetails details,
                                                                        @Nullable String offerToken) {
        BillingFlowParams.ProductDetailsParams.Builder params =
                BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details);
        // One-time products without a configured offer have no token; setting an
        // empty one is rejected by the billing library.
        if (offerToken != null && !offerToken.isEmpty()) {
            params.setOfferToken(offerToken);
        }
        return params.build();
    }

    /**
     * Builds and launches a billing flow, applying the fraud-prevention
     * identifiers and the personalized-offer flag configured on this instance.
     *
     * <p>Every purchase path in this class funnels through here so those settings
     * can never be applied inconsistently.
     *
     * @param products     what to buy; the first one is the base item.
     * @param updateParams subscription upgrade/downgrade params, or null for a
     *                     plain purchase.
     */
    private String launchFlow(Activity activity,
                              List<BillingFlowParams.ProductDetailsParams> products,
                              @Nullable BillingFlowParams.SubscriptionUpdateParams updateParams) {
        BillingFlowParams.Builder flowParams = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(products);
        if (obfuscatedAccountId != null && !obfuscatedAccountId.isEmpty()) {
            flowParams.setObfuscatedAccountId(obfuscatedAccountId);
        }
        if (obfuscatedProfileId != null && !obfuscatedProfileId.isEmpty()) {
            flowParams.setObfuscatedProfileId(obfuscatedProfileId);
        }
        if (offerPersonalized) {
            flowParams.setIsOfferPersonalized(true);
        }
        if (updateParams != null) {
            flowParams.setSubscriptionUpdateParams(updateParams);
        }
        if (updateParams == null) replacedPurchaseToken = null;
        flowErrorReported.set(false);
        BillingResult result = billingClient.launchBillingFlow(activity, flowParams.build());
        if (result.getResponseCode() != BillingClient.BillingResponseCode.OK
                && result.getResponseCode() != BillingClient.BillingResponseCode.USER_CANCELED) {
            reportFlowError(result);
        }
        return handleBillingResult(result);
    }

    /**
     * Upgrades or downgrades a subscription.
     *
     * @param activity           The activity context.
     * @param newSubsId          The new subscription product ID.
     * @param oldPurchaseToken   The purchase token of the current subscription to replace.
     * @param replacementMode    The replacement mode (proration mode).
     * @return Result message.
     */
    public String updateSubscription(Activity activity, String newSubsId, String oldPurchaseToken,
                                      SubscriptionReplacementMode replacementMode) {
        return updateSubscription(activity, newSubsId, null, oldPurchaseToken, replacementMode);
    }

    /**
     * Upgrades or downgrades a subscription onto one <b>specific</b> offer of the
     * new product.
     *
     * <p>Needed when the target subscription has several base plans or offers and
     * the user picked one — the no-token overload would otherwise fall back to
     * Play's last offer.
     *
     * @param activity         The activity context.
     * @param newSubsId        The new subscription product ID.
     * @param offerToken       Offer token from {@link OfferInfo#getOfferToken()},
     *                         or null to let the library choose.
     * @param oldPurchaseToken The purchase token of the current subscription to replace.
     * @param replacementMode  The replacement mode (proration mode).
     * @return Result message.
     * @since 4.4.0
     */
    public String updateSubscription(Activity activity, String newSubsId, @Nullable String offerToken,
                                      String oldPurchaseToken, SubscriptionReplacementMode replacementMode) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            Log.e(Tag, "Invalid activity context");
            notifyListener("Invalid activity");
            return "Invalid activity context";
        }
        if (subProductDetailsMap == null || subProductDetailsMap.isEmpty()) {
            Log.e(Tag, "Subscription products not initialized");
            refreshProductDetails();
            notifyListener("Billing not initialized");
            return "Billing not initialized";
        }
        ProductDetails productDetails = subProductDetailsMap.get(newSubsId);
        if (productDetails == null) {
            Log.e(Tag, "Subscription not found: " + newSubsId);
            notifyListener("Subscription not available");
            return "Invalid subscription ID";
        }
        if (billingClient == null || !billingClient.isReady()) {
            Log.e(Tag, "BillingClient not ready");
            notifyListener("Billing service unavailable");
            return "Billing service unavailable";
        }
        String resolvedToken = offerToken;
        if (resolvedToken == null || resolvedToken.isEmpty()) {
            List<ProductDetails.SubscriptionOfferDetails> offers = productDetails.getSubscriptionOfferDetails();
            if (offers == null || offers.isEmpty()) {
                Log.e(Tag, "No subscription offers found");
                notifyListener("No available offers");
                return "No subscription offers available";
            }
            resolvedToken = findBestOfferToken(newSubsId, offers);
        }

        // Build subscription update params
        BillingFlowParams.SubscriptionUpdateParams updateParams = BillingFlowParams.SubscriptionUpdateParams
                .newBuilder()
                .setOldPurchaseToken(oldPurchaseToken)
                .setSubscriptionReplacementMode(replacementMode.getMode())
                .build();

        Log.d(Tag, "Updating subscription from token: " + oldPurchaseToken + " to: " + newSubsId);
        this.currentProductId = newSubsId;
        this.currentTypeIAP = TYPE_IAP.SUBSCRIPTION;
        // A deferred change keeps the current plan until it renews
        replacedPurchaseToken = replacementMode == SubscriptionReplacementMode.DEFERRED ? null : oldPurchaseToken;
        return launchFlow(activity, Collections.singletonList(productParams(productDetails, resolvedToken)), updateParams);
    }

    /**
     * Upgrades a subscription to a higher tier.
     * Uses CHARGE_PRORATED_PRICE mode - user pays the difference immediately.
     *
     * @param activity   The activity context.
     * @param newSubsId  The new (higher tier) subscription product ID.
     * @return Result message.
     */
    public String upgradeSubscription(Activity activity, String newSubsId) {
        PurchaseResult currentSub = getFirstActiveSubscription();
        if (currentSub == null) {
            Log.e(Tag, "No active subscription to upgrade");
            notifyListener("No active subscription");
            return "No active subscription to upgrade";
        }
        return updateSubscription(activity, newSubsId, currentSub.getPurchaseToken(),
                SubscriptionReplacementMode.CHARGE_PRORATED_PRICE);
    }

    /**
     * Downgrades a subscription to a lower tier.
     * Uses DEFERRED mode - change takes effect at next renewal.
     *
     * @param activity   The activity context.
     * @param newSubsId  The new (lower tier) subscription product ID.
     * @return Result message.
     */
    public String downgradeSubscription(Activity activity, String newSubsId) {
        PurchaseResult currentSub = getFirstActiveSubscription();
        if (currentSub == null) {
            Log.e(Tag, "No active subscription to downgrade");
            notifyListener("No active subscription");
            return "No active subscription to downgrade";
        }
        return updateSubscription(activity, newSubsId, currentSub.getPurchaseToken(),
                SubscriptionReplacementMode.DEFERRED);
    }

    /**
     * Upgrades or downgrades from a specific subscription.
     *
     * @param activity         The activity context.
     * @param currentSubsId    The current subscription product ID to replace.
     * @param newSubsId        The new subscription product ID.
     * @param replacementMode  The replacement mode.
     * @return Result message.
     */
    public String changeSubscription(Activity activity, String currentSubsId, String newSubsId,
                                      SubscriptionReplacementMode replacementMode) {
        PurchaseResult currentSub = getSubscription(currentSubsId);
        if (currentSub == null) {
            Log.e(Tag, "Subscription not found: " + currentSubsId);
            notifyListener("Subscription not found");
            return "Current subscription not found";
        }
        return updateSubscription(activity, newSubsId, currentSub.getPurchaseToken(), replacementMode);
    }

    /**
     * Gets the first active subscription.
     */
    @Nullable
    private PurchaseResult getFirstActiveSubscription() {
        List<PurchaseResult> usable = usableSubscriptions();
        return usable.isEmpty() ? null : usable.get(0);
    }

    /**
     * Subscription replacement modes for upgrade/downgrade.
     */
    public enum SubscriptionReplacementMode {
        /**
         * The new subscription takes effect immediately, and the user is charged full price.
         * The remaining value from the old subscription is prorated for time.
         */
        WITH_TIME_PRORATION(BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITH_TIME_PRORATION),

        /**
         * The new subscription takes effect immediately, and the user is charged the price
         * difference (upgrade only). Best for upgrades.
         */
        CHARGE_PRORATED_PRICE(BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_PRORATED_PRICE),

        /**
         * The new subscription takes effect immediately with full price charged.
         * Best when you want immediate revenue.
         */
        CHARGE_FULL_PRICE(BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE),

        /**
         * The new subscription takes effect at the next renewal date.
         * User keeps current subscription until then. Best for downgrades.
         */
        DEFERRED(BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.DEFERRED),

        /**
         * The new subscription takes effect immediately with no proration.
         * The billing date remains the same.
         */
        WITHOUT_PRORATION(BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITHOUT_PRORATION);

        private final int mode;

        SubscriptionReplacementMode(int mode) {
            this.mode = mode;
        }

        public int getMode() {
            return mode;
        }
    }

    private String findBestOfferToken(String subsId, List<ProductDetails.SubscriptionOfferDetails> offers) {
        String trialId = null;
        if (purchaseItemList != null) {
            for (PurchaseItem item : purchaseItemList) {
                if (subsId.equals(item.itemId)) {
                    trialId = item.trialId;
                    break;
                }
            }
        }
        for (ProductDetails.SubscriptionOfferDetails offer : offers) {
            if (offer.getOfferId() != null && offer.getOfferId().equals(trialId)) {
                return offer.getOfferToken();
            }
        }
        return offers.get(offers.size() - 1).getOfferToken();
    }

    private String handleBillingResult(BillingResult result) {
        switch (result.getResponseCode()) {
            case BillingClient.BillingResponseCode.SERVICE_TIMEOUT:
                return "Timeout";
            case BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED:
                return "Error processing request.";
            case BillingClient.BillingResponseCode.SERVICE_DISCONNECTED:
                return "Play Store service is not connected now";
            case BillingClient.BillingResponseCode.OK:
                return "Billing flow started";
            case BillingClient.BillingResponseCode.USER_CANCELED:
                notifyListener("Purchase canceled");
                return "Purchase canceled";
            case BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE:
                notifyListener("Network unavailable");
                return "Network unavailable";
            case BillingClient.BillingResponseCode.BILLING_UNAVAILABLE:
                notifyListener("Billing not supported for type of request");
                return "Billing not supported for type of request";
            case BillingClient.BillingResponseCode.ITEM_UNAVAILABLE:
                return "Item not available";
            case BillingClient.BillingResponseCode.DEVELOPER_ERROR:
                notifyListener("Error completing request");
                return "Error completing request";
            case BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED:
                notifyListener("Item already owned");
                return "Item already owned";
            default:
                notifyListener("Error: " + result.getDebugMessage());
                return "Error code: " + result.getResponseCode();
        }
    }

    private void notifyListener(String message) {
        if (purchaseListener != null) {
            mainHandler.post(() -> {
                if (purchaseListener != null) {
                    purchaseListener.displayErrorMessage(message);
                }
            });
        }
    }

    public void consumePurchase() {
        if (currentProductId == null || currentProductId.isEmpty()) {
            Log.e(Tag, "Consume Purchase false: productId null");
            return;
        }
        consumePurchase(currentProductId);
    }

    /**
     * Consumes a purchased product, allowing it to be purchased again.
     * Call this after you have granted the user their items/credits.
     *
     * <p>For consumable products (e.g., coins, gems), you must consume the purchase
     * to allow the user to buy it again. The flow should be:</p>
     * <ol>
     *   <li>User purchases product</li>
     *   <li>onProductPurchased callback fires</li>
     *   <li>Grant user their items (update balance, etc.)</li>
     *   <li>Call consumePurchase(productId)</li>
     *   <li>onPurchaseConsumed callback fires (if listener set)</li>
     * </ol>
     *
     * @param productId The product ID to consume.
     */
    public void consumePurchase(String productId) {
        if (!isClientReady()) {
            Log.e(Tag, "Billing client not connected. Cannot consume purchase.");
            return;
        }
        billingClient.queryPurchasesAsync(
                QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
                (billingResult, list) -> {
                    if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK && list != null) {
                        for (Purchase purchase : list) {
                            // Play refuses to consume what is not paid yet
                            if (purchase.getPurchaseState() == Purchase.PurchaseState.PURCHASED
                                    && purchase.getProducts().contains(productId)) {
                                ConsumeParams consumeParams = ConsumeParams.newBuilder()
                                        .setPurchaseToken(purchase.getPurchaseToken())
                                        .build();
                                billingClient.consumeAsync(consumeParams, (consumeResult, purchaseToken) -> {
                                    if (consumeResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                                        Log.d(Tag, "Purchase consumed successfully: " + purchaseToken);
                                        // Notify listener about consumption
                                        notifyPurchaseHistoryEvent(purchase, productId, true);
                                        // Remove from owned list
                                        stringList.removeAll(purchase.getProducts());
                                        verifyPurchased(false);
                                    } else {
                                        Log.e(Tag, "Failed to consume purchase: " + consumeResult.getDebugMessage());
                                        reportError(BillingError.Operation.CONSUME, consumeResult, productId);
                                    }
                                });
                            }
                        }
                    } else {
                        Log.e(Tag, "Cannot consume " + productId + ": " + billingResult.getDebugMessage());
                        reportError(BillingError.Operation.CONSUME, billingResult, productId);
                    }
                }
        );
    }

    /**
     * Refreshes and retrieves all current purchases from Google Play.
     * This fetches both INAPP and subscription purchases.
     * Results are available via the existing purchase tracking.
     *
     * Note: For consumed purchases, you must track them yourself using PurchaseHistoryListener.
     * Google's queryPurchaseHistoryAsync is deprecated in Billing Library 8+.
     */
    public void refreshPurchases() {
        refreshPurchases(BillingClient.ProductType.INAPP);
        refreshPurchases(BillingClient.ProductType.SUBS);
    }

    /**
     * Refreshes and retrieves current purchases for a specific product type.
     *
     * @param productType BillingClient.ProductType.INAPP or BillingClient.ProductType.SUBS
     */
    public void refreshPurchases(String productType) {
        if (!isClientReady()) {
            Log.e(Tag, "Billing client not connected. Cannot refresh purchases.");
            return;
        }
        billingClient.queryPurchasesAsync(
                purchasesQuery(productType),
                (billingResult, purchases) -> {
                    if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                        Log.d(Tag, "Purchases refreshed: " + purchases.size() + " for " + productType);
                        updatePendingPurchases(purchases, productType);
                        List<String> ownedInApp = new ArrayList<>();
                        List<PurchaseResult> ownedSubs = new ArrayList<>();
                        for (Purchase purchase : purchases) {
                            Log.d(Tag, "Active purchase - Products: " + purchase.getProducts() +
                                    ", Time: " + purchase.getPurchaseTime() +
                                    ", Quantity: " + purchase.getQuantity() +
                                    ", Acknowledged: " + purchase.isAcknowledged());
                            if (purchase.getPurchaseState() != Purchase.PurchaseState.PURCHASED) {
                                continue;
                            }
                            acknowledgePurchaseIfNeeded(purchase);
                            // Update internal tracking
                            if (productType.equals(BillingClient.ProductType.INAPP)) {
                                for (String productId : purchase.getProducts()) {
                                    if (!ownedInApp.contains(productId)) {
                                        ownedInApp.add(productId);
                                    }
                                }
                            } else if (productType.equals(BillingClient.ProductType.SUBS)) {
                                String productId = purchase.getProducts().isEmpty() ? "" : purchase.getProducts().get(0);
                                addOwnedSubscription(ownedSubs, toSubsPurchaseResult(purchase), productId);
                            }
                        }
                        if (productType.equals(BillingClient.ProductType.INAPP)) {
                            applyOwnedInApp(ownedInApp);
                        } else if (productType.equals(BillingClient.ProductType.SUBS)) {
                            applyOwnedSubs(ownedSubs);
                        }
                    } else {
                        Log.e(Tag, "Failed to refresh purchases: " + billingResult.getDebugMessage());
                    }
                }
        );
    }

    /**
     * Gets the PurchaseItem configuration for a product ID.
     *
     * @param productId The product ID to look up.
     * @return The PurchaseItem or null if not found.
     */
    public PurchaseItem getPurchaseItem(String productId) {
        if (purchaseItemList == null) return null;
        for (PurchaseItem item : purchaseItemList) {
            if (productId.equals(item.itemId)) {
                return item;
            }
        }
        return null;
    }

    /**
     * Checks if user has an active subscription (including cancelled but not expired).
     *
     * @return true if user has any active subscription, false otherwise.
     */
    public boolean isSubscribed() {
        return !usableSubscriptions().isEmpty();
    }

    /**
     * Checks if user has a specific active subscription.
     *
     * @param subscriptionId The subscription product ID to check.
     * @return true if the subscription is active, false otherwise.
     */
    public boolean isSubscribed(String subscriptionId) {
        for (PurchaseResult result : usableSubscriptions()) {
            if (result.getProductId().contains(subscriptionId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gets the subscription state for a specific subscription.
     *
     * @param subscriptionId The subscription product ID.
     * @return The subscription state, or EXPIRED if not found.
     */
    public PurchaseResult.SubscriptionState getSubscriptionState(String subscriptionId) {
        for (PurchaseResult result : purchaseResultList) {
            if (result.getProductId().contains(subscriptionId)) {
                return result.getSubscriptionState();
            }
        }
        return PurchaseResult.SubscriptionState.EXPIRED;
    }

    /**
     * Gets all active subscriptions with their states.
     *
     * @return List of subscription PurchaseResults.
     */
    public List<PurchaseResult> getActiveSubscriptions() {
        return usableSubscriptions();
    }

    /**
     * Checks if any subscription is cancelled but still has access.
     *
     * @return true if user has a cancelled subscription.
     */
    public boolean hasSubscriptionCancelled() {
        for (PurchaseResult result : usableSubscriptions()) {
            if (!result.isAutoRenewing()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if all subscriptions will auto-renew.
     *
     * @return true if all subscriptions are set to auto-renew.
     */
    public boolean willSubscriptionsRenew() {
        if (purchaseResultList.isEmpty()) {
            return false;
        }
        for (PurchaseResult result : usableSubscriptions()) {
            if (!result.isAutoRenewing()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Gets the subscription result for a specific product.
     *
     * @param subscriptionId The subscription product ID.
     * @return The PurchaseResult or null if not found.
     */
    @Nullable
    public PurchaseResult getSubscription(String subscriptionId) {
        for (PurchaseResult result : purchaseResultList) {
            if (result.getProductIds().contains(subscriptionId)) {
                return result;
            }
        }
        return null;
    }

    // ==================== Subscription Verification Methods ====================

    /**
     * Verifies a subscription with your backend server to get the expiry date.
     * Requires setting a {@link SubscriptionVerificationCallback} via
     * {@link #setSubscriptionVerificationCallback(SubscriptionVerificationCallback)}.
     *
     * <p>After verification, the expiry time will be stored in the PurchaseResult
     * and can be retrieved via {@link #getSubscriptionExpiryTime(String)}.</p>
     *
     * @param subscriptionId The subscription product ID to verify.
     * @param listener       Callback for verification result.
     */
    public void verifySubscription(String subscriptionId, SubscriptionVerificationListener listener) {
        if (subscriptionVerificationCallback == null) {
            Log.e(Tag, "SubscriptionVerificationCallback not set. Call setSubscriptionVerificationCallback first.");
            if (listener != null) {
                listener.onVerificationFailed("Verification callback not configured");
            }
            return;
        }

        PurchaseResult subscription = getSubscription(subscriptionId);
        if (subscription == null) {
            Log.e(Tag, "Subscription not found: " + subscriptionId);
            if (listener != null) {
                listener.onVerificationFailed("Subscription not found");
            }
            return;
        }

        String packageName = application.getPackageName();
        String purchaseToken = subscription.getPurchaseToken();

        subscriptionVerificationCallback.verifySubscription(
                packageName,
                subscriptionId,
                purchaseToken,
                new SubscriptionVerificationCallback.VerificationResultListener() {
                    @Override
                    public void onVerified(@NonNull SubscriptionVerificationCallback.SubscriptionDetails details) {
                        // Update the PurchaseResult with expiry time
                        applyVerifiedDetails(subscription, details);
                        // A refresh during verification replaces the stored entry
                        PurchaseResult current = findSubscriptionByToken(purchaseToken);
                        if (current != null && current != subscription) {
                            applyVerifiedDetails(current, details);
                        }

                        Log.d(Tag, "Subscription verified: " + subscriptionId +
                                ", expiry: " + subscription.getExpiryTimeFormatted());

                        if (listener != null) {
                            listener.onVerified(subscription);
                        }
                    }

                    @Override
                    public void onVerificationFailed(@Nullable String errorMessage) {
                        Log.e(Tag, "Subscription verification failed: " + errorMessage);
                        if (listener != null) {
                            listener.onVerificationFailed(errorMessage);
                        }
                    }
                }
        );
    }

    private static void applyVerifiedDetails(PurchaseResult result,
                                             SubscriptionVerificationCallback.SubscriptionDetails details) {
        result.setExpiryTime(details.getExpiryTimeMillis());
        // Left out by a callback that only reports the expiry; Play's own value stands then
        if (details.isAutoRenewingSet()) {
            result.setAutoRenewing(details.isAutoRenewing());
        }
    }

    /**
     * Verifies all active subscriptions with your backend server.
     *
     * @param listener Callback for each verification result.
     */
    public void verifyAllSubscriptions(SubscriptionVerificationListener listener) {
        if (purchaseResultList.isEmpty()) {
            Log.d(Tag, "No subscriptions to verify");
            return;
        }

        for (PurchaseResult result : purchaseResultList) {
            String subscriptionId = result.getFirstProductId();
            if (subscriptionId != null) {
                verifySubscription(subscriptionId, listener);
            }
        }
    }

    /**
     * Gets the subscription expiry time in milliseconds.
     * Returns 0 if not verified or subscription not found.
     *
     * @param subscriptionId The subscription product ID.
     * @return Expiry time in milliseconds, or 0 if not available.
     */
    public long getSubscriptionExpiryTime(String subscriptionId) {
        PurchaseResult subscription = getSubscription(subscriptionId);
        if (subscription != null && subscription.isExpiryVerified()) {
            return subscription.getExpiryTime();
        }
        return 0;
    }

    /**
     * Gets the subscription expiry time as a formatted string.
     *
     * @param subscriptionId The subscription product ID.
     * @return Formatted expiry date, or "Not verified" if not available.
     */
    public String getSubscriptionExpiryTimeFormatted(String subscriptionId) {
        PurchaseResult subscription = getSubscription(subscriptionId);
        if (subscription != null) {
            return subscription.getExpiryTimeFormatted();
        }
        return "Not found";
    }

    /**
     * Gets the subscription expiry time as a formatted string with custom pattern.
     *
     * @param subscriptionId The subscription product ID.
     * @param pattern        The date format pattern (e.g., "yyyy-MM-dd").
     * @return Formatted expiry date, or "Not verified" if not available.
     */
    public String getSubscriptionExpiryTimeFormatted(String subscriptionId, String pattern) {
        PurchaseResult subscription = getSubscription(subscriptionId);
        if (subscription != null) {
            return subscription.getExpiryTimeFormatted(pattern);
        }
        return "Not found";
    }

    /**
     * Gets the remaining days until subscription expiry.
     *
     * @param subscriptionId The subscription product ID.
     * @return Remaining days, 0 if expired, or -1 if not verified/not found.
     */
    public int getSubscriptionRemainingDays(String subscriptionId) {
        PurchaseResult subscription = getSubscription(subscriptionId);
        if (subscription != null) {
            return subscription.getRemainingDays();
        }
        return -1;
    }

    /**
     * Checks if a subscription has expired based on verified expiry time.
     *
     * @param subscriptionId The subscription product ID.
     * @return true if expired, false if not expired or not verified.
     */
    public boolean isSubscriptionExpired(String subscriptionId) {
        PurchaseResult subscription = getSubscription(subscriptionId);
        if (subscription != null && subscription.isExpiryVerified()) {
            return subscription.isExpired();
        }
        return false;
    }

    /**
     * Listener for subscription verification results.
     */
    public interface SubscriptionVerificationListener {
        /**
         * Called when verification succeeds.
         *
         * @param subscription The verified subscription with expiry time set.
         */
        void onVerified(PurchaseResult subscription);

        /**
         * Called when verification fails.
         *
         * @param errorMessage Description of the error.
         */
        void onVerificationFailed(@Nullable String errorMessage);
    }

    /**
     * Checks if user has a lifetime premium purchase.
     * This is an INAPP purchase with LIFETIME_PREMIUM or REMOVE_ADS category.
     *
     * @return true if user has any lifetime purchase, false otherwise.
     */
    public boolean hasLifetimePurchase() {
        for (String productId : stringList) {
            PurchaseItem item = getPurchaseItem(productId);
            if (item != null && item.isLifetimePurchase()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if user has a "Remove Ads" purchase specifically.
     *
     * @return true if user has a remove ads purchase, false otherwise.
     */
    public boolean hasRemoveAdsPurchase() {
        for (String productId : stringList) {
            PurchaseItem item = getPurchaseItem(productId);
            if (item != null && item.category == PurchaseItem.PurchaseCategory.REMOVE_ADS) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if user has a "Lifetime Premium" purchase specifically.
     *
     * @return true if user has a lifetime premium purchase, false otherwise.
     */
    public boolean hasLifetimePremium() {
        for (String productId : stringList) {
            PurchaseItem item = getPurchaseItem(productId);
            if (item != null && item.category == PurchaseItem.PurchaseCategory.LIFETIME_PREMIUM) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if a specific product has been purchased and is currently owned.
     *
     * @param productId The product ID to check.
     * @return true if the product is owned, false otherwise.
     */
    public boolean hasLifetimePurchase(String productId) {
        return stringList.contains(productId);
    }

    /**
     * Checks if ads should be disabled based on any purchase type.
     * Returns true for subscriptions, lifetime premium, or remove ads purchases.
     * This is useful for the ads library integration.
     *
     * @return true if ads should be disabled, false otherwise.
     */
    public boolean shouldDisableAds() {
        return isPurchased();
    }

    /**
     * Gets the type of purchase that is disabling ads.
     *
     * @return PurchaseType indicating why ads are disabled, or NONE if not purchased.
     */
    public PurchaseType getActivePurchaseType() {
        if (isSubscribed()) {
            return PurchaseType.SUBSCRIPTION;
        }
        if (hasLifetimePremium()) {
            return PurchaseType.LIFETIME_PREMIUM;
        }
        if (hasRemoveAdsPurchase()) {
            return PurchaseType.REMOVE_ADS;
        }
        if (hasLifetimePurchase()) {
            return PurchaseType.LIFETIME;
        }
        if (isPurchased) {
            return PurchaseType.UNKNOWN;
        }
        return PurchaseType.NONE;
    }

    /**
     * Gets the category of a purchased product.
     *
     * @param productId The product ID to check.
     * @return The PurchaseCategory or null if not found.
     */
    public PurchaseItem.PurchaseCategory getPurchaseCategory(String productId) {
        PurchaseItem item = getPurchaseItem(productId);
        return item != null ? item.category : null;
    }

    /**
     * Enum representing the type of purchase for ad-disabling purposes.
     */
    public enum PurchaseType {
        /** No active purchase */
        NONE,
        /** Active recurring subscription */
        SUBSCRIPTION,
        /** Lifetime premium - one-time purchase with full premium access */
        LIFETIME_PREMIUM,
        /** Remove ads - one-time purchase to remove ads only */
        REMOVE_ADS,
        /** Other lifetime purchase (feature unlock, etc.) */
        LIFETIME,
        /** Consumable purchase - does not disable ads */
        CONSUMABLE,
        /** Legacy or unknown purchase type */
        UNKNOWN
    }

    /**
     * @deprecated Use {@link #getPrice(String)} with an explicit product id.
     */
    @Deprecated
    public String getPrice() {
        return getPrice(currentProductId);
    }

    /**
     * Returns the formatted price for any product (one-time purchase or subscription).
     * <p>For subscriptions, this returns the <b>base</b> recurring price (post-trial,
     * post-intro). For one-time products, the price from
     * {@link ProductDetails.OneTimePurchaseOfferDetails#getFormattedPrice()}.
     *
     * @param productId Play product id previously passed to {@code queryProductDetails}.
     * @return Locale-formatted price (e.g. {@code "$9.99"}), or empty string if details
     *         have not been loaded yet for this product.
     */
    public String getPrice(String productId) {
        ProductDetails productDetails = productDetailsMap.get(productId);
        if (productDetails == null) {
            return "";
        }
        if (productDetails.getProductType().equals(BillingClient.ProductType.INAPP)) {
            ProductDetails.OneTimePurchaseOfferDetails offer = productDetails.getOneTimePurchaseOfferDetails();
            return offer != null ? offer.getFormattedPrice() : "";
        } else {
            return getPriceSub(productId);
        }
    }

    /**
     * Returns the formatted base (post-trial / post-intro) price for a subscription.
     * <p>Resolved via {@link #getBaseOffer(String)}, so multi-offer products return
     * the {@code INFINITE_RECURRING} phase rather than whichever offer happens to
     * be last in the list.
     *
     * @param productId Subscription product id.
     * @return Locale-formatted price (e.g. {@code "$9.99"}), or empty string if no
     *         subscription details are loaded.
     */
    public String getPriceSub(String productId) {
        OfferInfo base = getBaseOffer(productId);
        return base != null ? base.getBasePrice() : "";
    }

    /**
     * Returns the full pricing-phase list of the resolved base offer — useful for
     * paywalls that want to render every phase (trial → intro → recurring).
     *
     * @param productId Subscription product id.
     * @return The base offer's {@link ProductDetails.PricingPhase} list, or an
     *         empty list if the product has no loaded offers.
     */
    public List<ProductDetails.PricingPhase> getPricePricingPhaseList(String productId) {
        OfferInfo base = getBaseOffer(productId);
        return base != null ? base.getPricingPhases() : new ArrayList<>();
    }

    /**
     * Formatted introductory price (the discounted, finite-recurring phase) across
     * all offers of a subscription.
     * <p>Scans every offer attached to the product and returns the first one that
     * exposes an introductory pricing phase. Returns empty string if no offer has
     * an intro price or the product is not a subscription.
     *
     * @param productId Subscription product id.
     * @return Locale-formatted intro price (e.g. {@code "$1.99"}), or empty string.
     */
    public String getIntroductorySubPrice(String productId) {
        for (OfferInfo info : getOffers(productId)) {
            if (info.getHasIntroPrice() && info.getIntroPrice() != null) {
                return info.getIntroPrice();
            }
        }
        return "";
    }

    /**
     * Returns the ISO-4217 currency code for a product's price.
     *
     * @param productId Play product id.
     * @param typeIAP   {@link TYPE_IAP#PURCHASE} for one-time products,
     *                  {@link TYPE_IAP#SUBSCRIPTION} for subscriptions.
     * @return Currency code (e.g. {@code "USD"}), or empty string if details are
     *         not loaded.
     */
    public String getCurrency(String productId, int typeIAP) {
        ProductDetails productDetails = typeIAP == TYPE_IAP.PURCHASE ? inAppProductDetailsMap.get(productId) : subProductDetailsMap.get(productId);
        if (productDetails == null) {
            return "";
        }
        if (typeIAP == TYPE_IAP.PURCHASE) {
            ProductDetails.OneTimePurchaseOfferDetails offer = productDetails.getOneTimePurchaseOfferDetails();
            return offer != null ? offer.getPriceCurrencyCode() : "";
        } else {
            // Resolve via the base offer so trial/intro phases don't skew the result.
            OfferInfo base = getBaseOffer(productId);
            if (base != null) {
                return base.getCurrencyCode();
            }
        }
        return "";
    }

    /**
     * Raw numeric price (currency unit, not micros) — useful for analytics events
     * that expect a {@code double} amount.
     *
     * @param productId Play product id.
     * @param typeIAP   {@link TYPE_IAP#PURCHASE} or {@link TYPE_IAP#SUBSCRIPTION}.
     * @return Price as a {@code double} (e.g. {@code 9.99}), or {@code 0.0} if
     *         details have not been loaded.
     */
    public double getPriceWithoutCurrency(String productId, int typeIAP) {
        ProductDetails productDetails = typeIAP == TYPE_IAP.PURCHASE ? inAppProductDetailsMap.get(productId) : subProductDetailsMap.get(productId);
        if (productDetails == null) {
            return 0.0;
        }
        if (typeIAP == TYPE_IAP.PURCHASE) {
            ProductDetails.OneTimePurchaseOfferDetails offer = productDetails.getOneTimePurchaseOfferDetails();
            return offer != null ? offer.getPriceAmountMicros() / 1_000_000.0 : 0.0;
        } else {
            // Resolve via the base offer so trial/intro phases don't skew the result.
            OfferInfo base = getBaseOffer(productId);
            if (base != null) {
                return base.getBasePriceMicros() / 1_000_000.0;
            }
        }
        return 0.0;
    }

    /**
     * Play Console title (includes the app name suffix Play appends, e.g.
     * {@code "Monthly Premium (My App)"}).
     *
     * @return Localized title, or {@code null} if the product is not loaded.
     */
    public String getProductTitle(String productId) {
        ProductDetails details = subProductDetailsMap.get(productId);
        if (details == null) details = inAppProductDetailsMap.get(productId);
        return details != null ? details.getTitle() : null;
    }

    /**
     * Clean Play Console product name (without the app-name suffix).
     *
     * @return Localized name, or {@code null} if the product is not loaded.
     */
    public String getProductName(String productId) {
        ProductDetails details = subProductDetailsMap.get(productId);
        if (details == null) details = inAppProductDetailsMap.get(productId);
        return details != null ? details.getName() : null;
    }

    /**
     * Localized Play Console product description.
     *
     * @return Description text, or {@code null} if the product is not loaded.
     */
    public String getProductDescription(String productId) {
        ProductDetails details = subProductDetailsMap.get(productId);
        if (details == null) details = inAppProductDetailsMap.get(productId);
        return details != null ? details.getDescription() : null;
    }

    /**
     * Escape hatch: returns the raw {@link ProductDetails} for callers that need
     * fields not surfaced by the typed helpers (e.g. one-time purchase metadata,
     * full subscription offer list with all base plans).
     *
     * @return The cached {@code ProductDetails}, or {@code null} if not loaded.
     */
    public ProductDetails getProductDetails(String productId) {
        ProductDetails details = subProductDetailsMap.get(productId);
        if (details == null) details = inAppProductDetailsMap.get(productId);
        return details;
    }

    /**
     * Whether any offer on this subscription includes a free-trial phase
     * ({@code priceAmountMicros == 0} with {@code FINITE_RECURRING}).
     *
     * @param productId Subscription product id.
     * @return {@code true} if at least one offer has a trial phase.
     */
    public boolean hasFreeTrial(String productId) {
        return getTrialOffer(productId) != null;
    }

    /**
     * Whether <b>this user</b> can currently start a free trial on this product.
     *
     * <p>Google Play filters the offer list per account: an account that has
     * already used the trial for a subscription simply does not receive that offer
     * in {@link ProductDetails}. So the presence of a trial offer <i>is</i> the
     * eligibility signal, and this method is the honestly-named way to ask.
     *
     * <p>Use it to choose paywall copy — "Start 7-day free trial" versus
     * "Subscribe" — instead of showing a trial the user cannot claim and having
     * Play charge them immediately.
     *
     * <p>Only meaningful once product details have loaded; see
     * {@link #isProductDetailsLoaded(String)}.
     *
     * @param productId Subscription product id.
     * @return true when a free-trial offer is available to this account.
     * @since 4.4.0
     */
    public boolean isEligibleForFreeTrial(String productId) {
        return getTrialOffer(productId) != null;
    }

    /**
     * Whether <b>this user</b> can currently claim an introductory price on this
     * product. Same per-account filtering as {@link #isEligibleForFreeTrial(String)}.
     *
     * @param productId Subscription product id.
     * @return true when an introductory offer is available to this account.
     * @since 4.4.0
     */
    public boolean isEligibleForIntroPrice(String productId) {
        return getIntroOffer(productId) != null;
    }

    /**
     * Whether any active subscription is in <b>account hold</b> — Play could not
     * charge the user and has suspended the subscription.
     *
     * <p>These users must not receive premium access. Pair with
     * {@link #showInAppMessages(Activity, InAppMessageListener)} to let Play walk
     * them through fixing their payment method.
     *
     * @return true when at least one subscription is on hold.
     * @since 4.4.0
     */
    public boolean hasSubscriptionOnHold() {
        for (PurchaseResult result : purchaseResultList) {
            if (result.isSuspended()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether any subscription has a plan change the user started but has not
     * paid for yet. The current plan remains the entitlement in force until it
     * completes.
     *
     * @return true when a pending plan change exists.
     * @since 4.4.0
     */
    public boolean hasPendingSubscriptionChange() {
        for (PurchaseResult result : purchaseResultList) {
            if (result.hasPendingPurchaseUpdate()) {
                return true;
            }
        }
        return false;
    }

    /**
     * ISO-8601 trial duration (e.g. {@code "P7D"}, {@code "P1W"}, {@code "P1M"}).
     *
     * @param productId Subscription product id.
     * @return Trial period string, or {@code null} if no offer has a trial phase.
     */
    public String getFreeTrialPeriod(String productId) {
        OfferInfo trial = getTrialOffer(productId);
        return trial != null ? trial.getTrialPeriod() : null;
    }

    /**
     * ISO-8601 base billing cycle (e.g. {@code "P1M"}, {@code "P1Y"}).
     * <p>Resolved from the {@code INFINITE_RECURRING} phase of the base offer, so
     * trial/intro phases do not skew the result.
     *
     * @param productId Subscription product id.
     * @return Billing period string, or {@code null} if no base offer is loaded.
     */
    public String getBillingPeriod(String productId) {
        OfferInfo base = getBaseOffer(productId);
        return base != null ? base.getBillingPeriod() : null;
    }

    /**
     * Returns every subscription offer attached to the given product, mapped to a
     * typed {@link OfferInfo} (trial / intro / base phases classified by recurrence
     * and price rather than list position).
     * <p>Use this when a single subscription product has multiple offers — e.g. a
     * base plan, a 7-day free-trial offer, and a 50%-off introductory offer — and
     * the paywall needs to render each option.
     *
     * @param productId Subscription product id.
     * @return Immutable {@link List} of offers (never {@code null}). Empty when the
     *         product is not a subscription or its details have not been loaded.
     * @since 3.5.7
     */
    @NonNull
    public List<OfferInfo> getOffers(String productId) {
        ProductDetails details = subProductDetailsMap.get(productId);
        if (details == null) return Collections.emptyList();
        List<ProductDetails.SubscriptionOfferDetails> offers = details.getSubscriptionOfferDetails();
        if (offers == null || offers.isEmpty()) return Collections.emptyList();
        List<OfferInfo> result = new ArrayList<>(offers.size());
        for (ProductDetails.SubscriptionOfferDetails offer : offers) {
            result.add(OfferInfo.Companion.from(productId, offer));
        }
        return result;
    }

    /**
     * Returns the first offer on this subscription that contains a free-trial
     * phase, or {@code null} if no offer has a trial.
     * <p>Free-trial phase = {@code priceAmountMicros == 0} with
     * {@code RecurrenceMode.FINITE_RECURRING}.
     *
     * @param productId Subscription product id.
     * @return Trial offer, or {@code null}.
     * @since 3.5.7
     */
    @Nullable
    public OfferInfo getTrialOffer(String productId) {
        for (OfferInfo info : getOffers(productId)) {
            if (info.isFreeTrial()) return info;
        }
        return null;
    }

    /**
     * Returns the "base" subscription offer — the one without trial or intro
     * pricing phases. If every offer has a promo phase, falls back to the last
     * offer in the list (Play's convention for the base plan).
     *
     * @param productId Subscription product id.
     * @return Base offer, or {@code null} if no subscription details are loaded.
     * @since 3.5.7
     */
    @Nullable
    public OfferInfo getBaseOffer(String productId) {
        List<OfferInfo> offers = getOffers(productId);
        if (offers.isEmpty()) return null;
        for (OfferInfo info : offers) {
            if (!info.isFreeTrial() && !info.getHasIntroPrice()) return info;
        }
        return offers.get(offers.size() - 1);
    }

    /**
     * Returns the first offer on this subscription that has an introductory
     * (discounted, finite-recurring) pricing phase, or {@code null} if none does.
     *
     * <p>An introductory offer charges a reduced price for a fixed number of
     * cycles before reverting to the recurring price — distinct from a free
     * trial, which charges nothing. See {@link #getTrialOffer(String)}.
     *
     * @param productId Subscription product id.
     * @return Introductory offer, or {@code null}.
     * @since 4.4.0
     */
    @Nullable
    public OfferInfo getIntroOffer(String productId) {
        for (OfferInfo info : getOffers(productId)) {
            if (info.getHasIntroPrice()) return info;
        }
        return null;
    }

    /**
     * Looks up a subscription offer by its Play Console offer id.
     *
     * @param productId Subscription product id.
     * @param offerId   Offer id configured in Play Console.
     * @return The matching offer, or {@code null} when the product has no such
     *         offer — including when the user is not eligible for it, since Play
     *         only returns offers the current account can actually redeem.
     * @since 4.4.0
     */
    @Nullable
    public OfferInfo getOfferById(String productId, String offerId) {
        if (offerId == null) return null;
        for (OfferInfo info : getOffers(productId)) {
            if (offerId.equals(info.getOfferId())) return info;
        }
        return null;
    }

    /**
     * Looks up a subscription offer by its Play Console base plan id.
     *
     * <p>Use this to pin a paywall row to a specific base plan (e.g. {@code
     * "monthly"} vs {@code "yearly"}) rather than relying on list order. When
     * several offers share the base plan, the first is returned — prefer the base
     * plan's own offer by checking {@link OfferInfo#isBaseOffer()}.
     *
     * @param productId   Subscription product id.
     * @param basePlanId  Base plan id configured in Play Console.
     * @return The matching offer, or {@code null}.
     * @since 4.4.0
     */
    @Nullable
    public OfferInfo getOfferByBasePlanId(String productId, String basePlanId) {
        if (basePlanId == null) return null;
        for (OfferInfo info : getOffers(productId)) {
            if (basePlanId.equals(info.getBasePlanId())) return info;
        }
        return null;
    }

    /**
     * Returns every offer carrying the given Play Console offer tag.
     *
     * <p>Tags are the supported way to drive a paywall from the Play Console
     * without shipping an app update: tag an offer {@code "popular"} or
     * {@code "winback"} and select it here by tag rather than by hard-coded id.
     *
     * @param productId Subscription product id.
     * @param tag       Offer tag; matched case-insensitively.
     * @return Matching offers, never {@code null}.
     * @since 4.4.0
     */
    @NonNull
    public List<OfferInfo> getOffersByTag(String productId, String tag) {
        List<OfferInfo> matches = new ArrayList<>();
        if (tag == null) return matches;
        for (OfferInfo info : getOffers(productId)) {
            if (info.hasTag(tag)) matches.add(info);
        }
        return matches;
    }

    /**
     * Returns the first offer carrying the given Play Console offer tag.
     *
     * @param productId Subscription product id.
     * @param tag       Offer tag; matched case-insensitively.
     * @return The matching offer, or {@code null}.
     * @since 4.4.0
     */
    @Nullable
    public OfferInfo getOfferByTag(String productId, String tag) {
        List<OfferInfo> matches = getOffersByTag(productId, tag);
        return matches.isEmpty() ? null : matches.get(0);
    }

    /**
     * Returns the offer with the lowest recurring cost per month, comparing plans
     * of different cadences on equal terms.
     *
     * <p>This is the "best value" badge on a paywall: a yearly plan at $59.99
     * beats a monthly at $9.99 because it normalizes to ~$5.00/month. Offers
     * whose period or price could not be resolved are skipped.
     *
     * @param productId Subscription product id.
     * @return The cheapest-per-month offer, or {@code null} when none can be
     *         normalized.
     * @since 4.4.0
     */
    @Nullable
    public OfferInfo getBestValueOffer(String productId) {
        OfferInfo best = null;
        long bestPerMonth = Long.MAX_VALUE;
        for (OfferInfo info : getOffers(productId)) {
            long perMonth = info.getPricePerMonthMicros();
            if (perMonth <= 0L) continue;
            if (perMonth < bestPerMonth) {
                bestPerMonth = perMonth;
                best = info;
            }
        }
        return best;
    }

    /**
     * Returns the offer that costs the user least for their first billing cycle —
     * a free trial beats an introductory price, which beats full price.
     *
     * <p>This is the "cheapest way in" for an acquisition-focused paywall, and is
     * deliberately different from {@link #getBestValueOffer(String)}, which
     * optimizes long-run cost.
     *
     * @param productId Subscription product id.
     * @return The offer with the lowest first-cycle price, or {@code null} when
     *         the product has no offers.
     * @since 4.4.0
     */
    @Nullable
    public OfferInfo getCheapestFirstCycleOffer(String productId) {
        OfferInfo best = null;
        long bestPrice = Long.MAX_VALUE;
        for (OfferInfo info : getOffers(productId)) {
            long price = info.getFirstCyclePriceMicros();
            if (price < bestPrice) {
                bestPrice = price;
                best = info;
            }
        }
        return best;
    }

    /**
     * Whether any offer on this subscription has an introductory price phase.
     *
     * @param productId Subscription product id.
     * @return {@code true} when an introductory offer exists.
     * @since 4.4.0
     */
    public boolean hasIntroductoryPrice(String productId) {
        return getIntroOffer(productId) != null;
    }

    /**
     * ISO-8601 duration of one introductory cycle (e.g. {@code "P1M"}).
     *
     * @param productId Subscription product id.
     * @return Intro period string, or {@code null} when there is no intro offer.
     * @since 4.4.0
     */
    @Nullable
    public String getIntroductoryPeriod(String productId) {
        OfferInfo intro = getIntroOffer(productId);
        return intro != null ? intro.getIntroPeriod() : null;
    }

    /**
     * Number of billing cycles the introductory price applies for.
     *
     * @param productId Subscription product id.
     * @return Cycle count, or 0 when there is no intro offer.
     * @since 4.4.0
     */
    public int getIntroductoryCycleCount(String productId) {
        OfferInfo intro = getIntroOffer(productId);
        return intro != null ? intro.getIntroCycleCount() : 0;
    }

    /**
     * Recurring price of the base offer normalized to one average month, in micros.
     *
     * @param productId Subscription product id.
     * @return Per-month micros, or 0 when the price or period is unavailable.
     * @since 4.4.0
     */
    public long getPricePerMonthMicros(String productId) {
        OfferInfo base = getBaseOffer(productId);
        return base != null ? base.getPricePerMonthMicros() : 0L;
    }

    /**
     * Recurring price of the base offer normalized to one average month, formatted
     * in the device locale (e.g. {@code "$5.00"}).
     *
     * <p>Play does not provide this string, so it is composed locally from the
     * price micros and the offer's currency. It is an approximation for display —
     * never present it as the amount that will be charged.
     *
     * @param productId Subscription product id.
     * @return Formatted per-month price, or empty string when unavailable.
     * @since 4.4.0
     */
    @NonNull
    public String getFormattedPricePerMonth(String productId) {
        OfferInfo base = getBaseOffer(productId);
        if (base == null) return "";
        return formatPrice(base.getPricePerMonthMicros(), base.getCurrencyCode());
    }

    /**
     * Whole-percent saving of {@code comparedProductId} against
     * {@code baseProductId}, normalized to a common monthly cadence.
     *
     * <p>The canonical use is the "Save 40%" badge on an annual plan: pass the
     * monthly product as the base and the yearly product as the comparison. Both
     * products' base offers are used, so trial and introductory phases do not
     * distort the result.
     *
     * @param baseProductId     The plan being compared against, usually monthly.
     * @param comparedProductId The plan the badge is for, usually yearly.
     * @return Whole-percent saving in {@code 0..100}; 0 when either plan is
     *         unavailable or the compared plan is not cheaper per month.
     * @since 4.4.0
     */
    public int getSavingsPercent(String baseProductId, String comparedProductId) {
        OfferInfo base = getBaseOffer(baseProductId);
        OfferInfo compared = getBaseOffer(comparedProductId);
        if (base == null || compared == null) return 0;
        return BillingPeriod.Companion.savingsPercent(
                base.getBasePriceMicros(),
                base.getBillingPeriod(),
                compared.getBasePriceMicros(),
                compared.getBillingPeriod());
    }

    /**
     * Formats a micros price with the device's locale conventions.
     *
     * @param priceMicros  Price × 1,000,000.
     * @param currencyCode ISO-4217 currency code, e.g. {@code "USD"}.
     * @return Formatted price, or empty string when the currency is unknown or
     *         the price is not positive.
     * @since 4.4.0
     */
    @NonNull
    public static String formatPrice(long priceMicros, String currencyCode) {
        if (priceMicros <= 0L || currencyCode == null || currencyCode.isEmpty()) {
            return "";
        }
        try {
            NumberFormat format = NumberFormat.getCurrencyInstance();
            Currency currency = Currency.getInstance(currencyCode);
            format.setCurrency(currency);
            // setCurrency() keeps the decimals of the device's own currency: $4.16 would read
            // "$4" on a Japanese phone.
            int decimals = currency.getDefaultFractionDigits();
            if (decimals >= 0) {
                format.setMinimumFractionDigits(decimals);
                format.setMaximumFractionDigits(decimals);
            }
            return format.format(priceMicros / 1_000_000.0);
        } catch (IllegalArgumentException e) {
            // Unknown/unsupported ISO-4217 code — better an empty price than a crash.
            Log.e(Tag, "Unknown currency code: " + currencyCode);
            return "";
        }
    }

    // ==================== One-time product offers (Billing 9) ====================

    /**
     * Returns every offer attached to a one-time (INAPP) product, mapped to a
     * typed {@link OneTimeOfferInfo}.
     *
     * <p>Play Billing 9 lets a one-time product carry multiple offers — a full
     * price plus, say, a 30%-off launch discount, a rental, or a pre-order. The
     * legacy {@link ProductDetails#getOneTimePurchaseOfferDetails()} exposes only
     * one of them; this returns the full list.
     *
     * @param productId One-time product id.
     * @return Immutable {@link List} of offers (never {@code null}). Empty when
     *         the product is a subscription or its details are not loaded.
     * @since 4.4.0
     */
    @NonNull
    public List<OneTimeOfferInfo> getOneTimeOffers(String productId) {
        ProductDetails details = inAppProductDetailsMap.get(productId);
        if (details == null) return Collections.emptyList();
        List<ProductDetails.OneTimePurchaseOfferDetails> offers = details.getOneTimePurchaseOfferDetailsList();
        if (offers == null || offers.isEmpty()) {
            // Older products expose only the single legacy offer.
            ProductDetails.OneTimePurchaseOfferDetails legacy = details.getOneTimePurchaseOfferDetails();
            if (legacy == null) return Collections.emptyList();
            return Collections.singletonList(OneTimeOfferInfo.Companion.from(productId, legacy));
        }
        List<OneTimeOfferInfo> result = new ArrayList<>(offers.size());
        for (ProductDetails.OneTimePurchaseOfferDetails offer : offers) {
            result.add(OneTimeOfferInfo.Companion.from(productId, offer));
        }
        return result;
    }

    /**
     * Looks up a one-time product offer by its Play Console offer id.
     *
     * @param productId One-time product id.
     * @param offerId   Offer id configured in Play Console.
     * @return The matching offer, or {@code null}.
     * @since 4.4.0
     */
    @Nullable
    public OneTimeOfferInfo getOneTimeOffer(String productId, String offerId) {
        if (offerId == null) return null;
        for (OneTimeOfferInfo info : getOneTimeOffers(productId)) {
            if (offerId.equals(info.getOfferId())) return info;
        }
        return null;
    }

    /**
     * Returns the cheapest currently-valid offer for a one-time product — the
     * discount to show when several are live.
     *
     * <p>Sold-out limited-quantity offers and offers outside their validity window
     * are skipped.
     *
     * @param productId One-time product id.
     * @return The cheapest purchasable offer, or {@code null} when none is
     *         currently purchasable.
     * @since 4.4.0
     */
    @Nullable
    public OneTimeOfferInfo getBestOneTimeOffer(String productId) {
        OneTimeOfferInfo best = null;
        long bestPrice = Long.MAX_VALUE;
        for (OneTimeOfferInfo info : getOneTimeOffers(productId)) {
            if (info.isSoldOut() || !info.isValidAt()) continue;
            if (info.getPriceMicros() < bestPrice) {
                bestPrice = info.getPriceMicros();
                best = info;
            }
        }
        return best;
    }

    public void setDiscount(double discount) {
        this.discount = discount;
    }

    public double getDiscount() {
        return discount;
    }

    /**
     * Records a PURCHASED purchase in this instance's owned-product state so
     * {@link #isPurchased()} and {@link #getOwnerIdSubs()} reflect it immediately.
     *
     * <p>Product type is resolved from the configured {@code subProductIdList} /
     * {@code inAppProductIdList} first, and only then from {@code productDetailsMap}.
     * This ordering matters: {@code productDetailsMap} is populated solely by a
     * successful {@code queryProductDetailsAsync}, and Play declines ids routinely
     * (see {@link #getUnfetchedProducts()}). Keying entitlement off it meant a
     * completed, acknowledged purchase could be dropped on the floor - the buyer kept
     * seeing ads until the next app launch, because {@link #verifyPurchased(boolean)}
     * only runs on billing-service connect. {@code verifyPurchased} already matched
     * against the configured lists; this brings the purchase path in line.</p>
     *
     * @param purchase  the PURCHASED purchase.
     * @param productId the product id the purchase was attributed to.
     */
    private void applyPurchasedEntitlement(Purchase purchase, String productId) {
        boolean isSubs = subProductIdList.contains(productId);
        boolean isInApp = inAppProductIdList.contains(productId);

        if (!isSubs && !isInApp) {
            // Not a configured id (e.g. promo code for a product this build doesn't
            // list). Fall back to Play's own classification when we have it.
            ProductDetails details = productDetailsMap.get(productId);
            if (details != null) {
                isSubs = BillingClient.ProductType.SUBS.equals(details.getProductType());
                isInApp = BillingClient.ProductType.INAPP.equals(details.getProductType());
            }
        }

        if (!isSubs && !isInApp) {
            // Last resort: the Purchase itself tells us whether it auto-renews.
            // Better to grant entitlement on a best guess than to silently keep
            // showing ads to someone who just paid.
            isSubs = purchase.isAutoRenewing();
            isInApp = !isSubs;
            Log.w(Tag, "Unrecognized product id '" + productId
                    + "'; inferred type " + (isSubs ? "SUBS" : "INAPP") + " from the purchase");
        }

        if (isSubs) {
            // The replaced plan is no longer owned; left in, it would also be the one the
            // next plan change tries to replace.
            String replacedToken = replacedPurchaseToken;
            replacedPurchaseToken = null;
            if (replacedToken != null && !replacedToken.equals(purchase.getPurchaseToken())) {
                PurchaseResult replaced = findSubscriptionByToken(replacedToken);
                if (replaced != null) purchaseResultList.remove(replaced);
            }
            isPurchased = true;
            handlePurchase(toSubsPurchaseResult(purchase), productId);
        } else {
            if (!stringList.contains(productId)) {
                stringList.add(productId);
            }
            // Consumables do not disable ads / grant premium.
            if (!isProductConsumable(productId)) {
                isPurchased = true;
            }
        }
    }

    /** Grants the purchase, then tells the app, so isPurchased() is already right in its callbacks. */
    private void completePurchase(Purchase purchase, String productId) {
        applyEntitlements(purchase, productId);
        mainHandler.post(() -> {
            if (purchaseListener != null) {
                purchaseListener.onProductPurchased(purchase.getOrderId(), purchase.getOriginalJson());
            }
        });
        // Restored/already-acknowledged purchases are history events too
        for (String id : productsOf(purchase, productId)) {
            notifyPurchaseHistoryEvent(purchase, id, false);
        }
    }

    /** One purchase can hold several products: add-ons or a bundle. */
    private static List<String> productsOf(Purchase purchase, String fallback) {
        List<String> products = purchase.getProducts();
        return products == null || products.isEmpty() ? Collections.singletonList(fallback) : products;
    }

    private void applyEntitlements(Purchase purchase, String productId) {
        idPurchased = productId;
        for (String id : productsOf(purchase, productId)) {
            applyPurchasedEntitlement(purchase, id);
        }
    }

    public void handlePurchase(Purchase purchase) {
        String productId = purchase.getProducts() != null && !purchase.getProducts().isEmpty() ? purchase.getProducts().get(0) : "Unknown Product";
        if (purchase.getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
            pendingPurchases.remove(purchase.getPurchaseToken());
            if (!purchase.isAcknowledged()) {
                AcknowledgePurchaseParams acknowledgePurchaseParams = AcknowledgePurchaseParams.newBuilder()
                        .setPurchaseToken(purchase.getPurchaseToken())
                        .build();
                billingClient.acknowledgePurchase(acknowledgePurchaseParams, new AcknowledgePurchaseResponseListener() {
                    @Override
                    public void onAcknowledgePurchaseResponse(@NonNull BillingResult billingResult) {
                        if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                            Log.d(Tag, "Purchase acknowledged successfully for product: " + productId);
                            acknowledgedTokens.add(purchase.getPurchaseToken());
                            completePurchase(purchase, productId);
                        } else {
                            Log.e(Tag, "Failed to acknowledge purchase: " + billingResult.getDebugMessage());
                            // The user has paid, so grant it as the restore paths do. The query
                            // acknowledges again; Play refunds after 3 days without one.
                            applyEntitlements(purchase, productId);
                            reportError(BillingError.Operation.ACKNOWLEDGE, billingResult, productId);
                            notifyListener("Failed to acknowledge purchase: " + billingResult.getDebugMessage());
                            mainHandler.postDelayed(() -> verifyPurchased(false), RETRY_DELAYS_MS[0]);
                        }
                    }
                });
            } else {
                Log.d(Tag, "Purchase already acknowledged for product: " + productId);
                completePurchase(purchase, productId);
            }
        } else if (purchase.getPurchaseState() == Purchase.PurchaseState.PENDING) {
            Log.d(Tag, "Purchase is pending for product: " + productId);
            PurchaseResult pending = toPendingResult(purchase, subProductIdList.contains(productId)
                    ? BillingClient.ProductType.SUBS : BillingClient.ProductType.INAPP);
            pendingPurchases.put(purchase.getPurchaseToken(), pending);
            mainHandler.post(() -> {
                if (billingEventListener != null) billingEventListener.onPurchasePending(pending);
            });
            notifyListener("Purchase pending for product: " + productId);
        } else {
            Log.d(Tag, "Purchase state unhandled: " + purchase.getPurchaseState() + " for product: " + productId);
            notifyListener("Purchase unhandled state for product: " + productId);
        }
    }

    /**
     * Notifies the purchase history listener about a purchase event.
     */
    private void notifyPurchaseHistoryEvent(Purchase purchase, String productId, boolean isConsumed) {
        if (purchaseHistoryListener != null) {
            // Use factory method to capture all available data
            PurchaseResult result = PurchaseResult.fromPurchase(purchase);
            // Set product type for better tracking
            ProductDetails details = productDetailsMap.get(productId);
            if (details != null) {
                result.setProductType(details.getProductType());
            }
            if (isConsumed) {
                result.markAsConsumed();
                mainHandler.post(() -> {
                    if (purchaseHistoryListener != null) purchaseHistoryListener.onPurchaseConsumed(productId, result);
                });
            } else {
                mainHandler.post(() -> {
                    if (purchaseHistoryListener != null) purchaseHistoryListener.onNewPurchase(productId, result);
                });
            }
        }
    }

    public void connectToGooglePlayBilling() {
        Log.d(Tag, "connectToGooglePlayBilling: client=" + (billingClient == null ? "null" : "set")
                + " isReady=" + (billingClient != null && billingClient.isReady())
                + " serviceConnected=" + isServiceConnected.get());
        // Guard on isServiceConnected — our own flag, written only by onBillingSetupFinished — and
        // NOT on the client's isReady(). Since enableAutoServiceReconnection() was added, a client
        // reports isReady() == true the instant it is built, before any setup has run. The old
        // isClientReady() guard therefore skipped startConnection() on every fresh client: setup
        // never began, neither callback branch ever fired, isBillingAvailable stayed false and
        // billing was dead for the life of the process with no error anywhere to show for it.
        // Play answers a second startConnection() during setup with DEVELOPER_ERROR, which would
        // report a failed init while the first one is still about to succeed.
        if (billingClient != null && !isServiceConnected.get() && isConnecting.compareAndSet(false, true)) {
            billingClient.startConnection(new BillingClientStateListener() {
                @Override
                public void onBillingSetupFinished(@NonNull BillingResult billingResult) {
                    isConnecting.set(false);
                    Log.d(Tag, "onBillingSetupFinished: code=" + billingResult.getResponseCode()
                            + " debug=" + billingResult.getDebugMessage());
                    if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                        isServiceConnected.set(true);
                        setupFailures.set(0);
                        Log.d(Tag, "Billing setup finished. Connected to Google Play.");
                        isBillingAvailable = true;
                        isBillingInitialized = Boolean.TRUE;
                        if (!inAppProductIdList.isEmpty()) {
                            queryProductDetails(new ArrayList<>(inAppProductIdList), BillingClient.ProductType.INAPP);
                        }
                        if (!subProductIdList.isEmpty()) {
                            queryProductDetails(new ArrayList<>(subProductIdList), BillingClient.ProductType.SUBS);
                        }
                        // onInitBillingFinished fires once verifyPurchased completes
                        // (or the setBillingListener timeout hits), never both.
                        verifyPurchased(true);
                    } else {
                        isServiceConnected.set(false);
                        isBillingAvailable = false;
                        isBillingInitialized = Boolean.FALSE;
                        Log.e(Tag, "Billing setup failed: " + billingResult.getDebugMessage());
                        notifyInitBillingFinished(billingResult.getResponseCode());
                        // Nothing else would ever try again: auto-reconnection only covers a
                        // client that was set up once and then dropped.
                        int attempt = setupFailures.getAndIncrement();
                        if (isRetryable(billingResult.getResponseCode()) && attempt < RETRY_DELAYS_MS.length) {
                            Log.w(Tag, "Retrying billing setup in " + RETRY_DELAYS_MS[attempt] + "ms");
                            mainHandler.postDelayed(setupRetry,
                                    RETRY_DELAYS_MS[attempt]);
                        }
                    }
                }

                @Override
                public void onBillingServiceDisconnected() {
                    Log.d(Tag, "onBillingServiceDisconnected");
                    isConnecting.set(false);
                    isServiceConnected.set(false);
                    // isBillingAvailable is deliberately left set: the client was set up
                    // successfully and enableAutoServiceReconnection() restores the
                    // connection on its own. isAvailable() ANDs it with the client's live
                    // isReady() state, so it reports false only while actually down —
                    // instead of latching false for the rest of the process and blocking
                    // every later purchase re-query and acknowledgment retry.
                    Log.w(Tag, "Billing service disconnected. Reconnecting automatically...");
                }
            });
        }
    }

    /**
     * Asks Play again for every configured product type that has products without details.
     *
     * <p>The library already retries a failed query a few times on its own. Call this when a
     * paywall opens and {@link #areAllProductDetailsLoaded()} is false, or after the user taps
     * Buy and gets "Billing not initialized" (the purchase methods also call it on that path).
     * Results arrive through {@link ProductDetailsListener}. A client whose setup never
     * finished is reconnected instead; a successful setup queries every type on its own.
     *
     * @since 4.4.13
     */
    public void refreshProductDetails() {
        if (billingClient == null) {
            Log.w(Tag, "refreshProductDetails: initBilling has not run");
            return;
        }
        if (!isServiceConnected.get()) {
            connectToGooglePlayBilling();
            return;
        }
        productQueryFailures.clear();
        if (hasMissingDetails(inAppProductIdList)) {
            queryProductDetails(new ArrayList<>(inAppProductIdList), BillingClient.ProductType.INAPP);
        }
        if (hasMissingDetails(subProductIdList)) {
            queryProductDetails(new ArrayList<>(subProductIdList), BillingClient.ProductType.SUBS);
        }
    }

    private boolean hasMissingDetails(List<String> productIds) {
        for (String id : productIds) {
            if (!productDetailsMap.containsKey(id)) return true;
        }
        return false;
    }

    /** Transient Play answers worth asking again; the rest will not change by waiting. */
    private static boolean isRetryable(int responseCode) {
        return responseCode == BillingClient.BillingResponseCode.ERROR
                || responseCode == BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE
                || responseCode == BillingClient.BillingResponseCode.SERVICE_DISCONNECTED
                || responseCode == BillingClient.BillingResponseCode.NETWORK_ERROR;
    }

    private void scheduleProductDetailsRetry(List<String> productIds, String productType, int responseCode) {
        if (!isRetryable(responseCode)) return;
        Integer previous = productQueryFailures.get(productType);
        int attempt = previous == null ? 0 : previous;
        productQueryFailures.put(productType, attempt + 1);
        if (attempt >= RETRY_DELAYS_MS.length) return;
        Log.w(Tag, "Retrying " + productType + " product details in " + RETRY_DELAYS_MS[attempt] + "ms");
        List<String> ids = new ArrayList<>(productIds);
        mainHandler.postDelayed(() -> queryProductDetails(ids, productType), RETRY_DELAYS_MS[attempt]);
    }

    public void queryProductDetails(List<String> productIds, String productType) {
        if (!isClientReady()) {
            // A successful setup queries every configured product, so connecting is the query.
            Log.e(Tag, "Billing client not connected. Connecting before querying product details.");
            connectToGooglePlayBilling();
            return;
        }
        List<QueryProductDetailsParams.Product> productList = new ArrayList<>();
        for (String productId : productIds) {
            productList.add(QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(productId)
                    .setProductType(productType)
                    .build());
        }
        QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder()
                .setProductList(productList)
                .build();
        billingClient.queryProductDetailsAsync(params, new ProductDetailsResponseListener() {
            @Override
            public void onProductDetailsResponse(@NonNull BillingResult billingResult, @NonNull QueryProductDetailsResult queryProductDetailsResult) {
                if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    productQueryFailures.remove(productType);
                    List<ProductDetails> productDetailsList = queryProductDetailsResult.getProductDetailsList();
                    // Only what was asked for: a query for some products must not drop the others
                    Map<String, ProductDetails> loaded = productType.equals(BillingClient.ProductType.INAPP)
                            ? inAppProductDetailsMap : subProductDetailsMap;
                    for (String productId : productIds) {
                        loaded.remove(productId);
                    }
                    for (ProductDetails productDetails : productDetailsList) {
                        productDetailsMap.put(productDetails.getProductId(), productDetails);
                        if (productType.equals(BillingClient.ProductType.INAPP)) {
                            inAppProductDetailsMap.put(productDetails.getProductId(), productDetails);
                        } else {
                            subProductDetailsMap.put(productDetails.getProductId(), productDetails);
                        }
                        Log.d(Tag, "Found Product: " + productDetails.getProductId() + " - " + productDetails.getTitle());
                    }
                    // Play reports ids it could not resolve; keep them so an empty
                    // paywall can be diagnosed instead of failing silently.
                    List<UnfetchedProduct> unfetched = queryProductDetailsResult.getUnfetchedProductList();
                    if (unfetched == null) {
                        unfetched = Collections.emptyList();
                    }
                    for (Iterator<Map.Entry<String, UnfetchedProduct>> it = unfetchedProducts.entrySet().iterator(); it.hasNext(); ) {
                        if (productType.equals(it.next().getValue().getProductType())) {
                            it.remove();
                        }
                    }
                    for (UnfetchedProduct product : unfetched) {
                        unfetchedProducts.put(product.getProductId(), product);
                        Log.e(Tag, "Unfetched product: " + product.getProductId()
                                + " (status " + product.getStatusCode() + ")");
                    }
                    notifyProductDetailsLoaded(productType, productDetailsList, unfetched);
                    notifyUpdateFinished();
                } else {
                    Log.e(Tag, "Error querying product details (" + productType + "): " + billingResult.getDebugMessage());
                    // Reported to ProductDetailsListener only. This used to reach
                    // PurchaseListener.displayErrorMessage too, so a paywall showed a purchase
                    // error — and logged one — when nobody had tapped Buy.
                    notifyProductDetailsFailed(productType, billingResult.getResponseCode(), billingResult.getDebugMessage());
                    scheduleProductDetailsRetry(productIds, productType, billingResult.getResponseCode());
                }
            }
        });
    }

    PurchasesUpdatedListener purchasesUpdatedListener = new PurchasesUpdatedListener() {
        @Override
        public void onPurchasesUpdated(@NonNull BillingResult billingResult, List<Purchase> list) {
            Log.e(Tag, "onPurchasesUpdated code: " + billingResult.getResponseCode());
            if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK && list != null && !list.isEmpty()) {
                boolean changed = false;
                for (Purchase purchase : list) {
                    if (isKnownSubscription(purchase)) {
                        changed = true;
                    } else {
                        handlePurchase(purchase);
                    }
                }
                if (changed) updatePurchaseStatus();
            } else if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                // Something changed, without saying what
                updatePurchaseStatus();
            } else if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.USER_CANCELED) {
                if (purchaseListener != null) {
                    mainHandler.post(() -> {
                        if (purchaseListener != null) {
                            purchaseListener.onUserCancelBilling();
                        }
                    });
                }
                Log.d(Tag, "onPurchasesUpdated: USER_CANCELED");
            } else {
                Log.d(Tag, "onPurchasesUpdated: Unexpected response: " + billingResult.getDebugMessage());
                if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
                    // The local state is behind Play's; without this the owner keeps seeing ads
                    verifyPurchased(false);
                }
                reportFlowError(billingResult);
                notifyListener("Purchase error: " + billingResult.getDebugMessage());
            }
        }
    };

    /**
     * Cancelling or restoring a subscription, here or on another device, sends its purchase
     * again with the same token. That is a change of state, not something newly bought.
     */
    private boolean isKnownSubscription(Purchase purchase) {
        return purchase.getPurchaseState() == Purchase.PurchaseState.PURCHASED
                && purchase.isAcknowledged()
                && findSubscriptionByToken(purchase.getPurchaseToken()) != null;
    }

    private void addItemsToList(List<PurchaseItem> purchaseItems) {
        inAppProductIdList.clear();
        subProductIdList.clear();
        for (PurchaseItem purchaseItem : purchaseItems) {
            if (purchaseItem.type == TYPE_IAP.PURCHASE) {
                inAppProductIdList.add(purchaseItem.itemId);
            } else if (purchaseItem.type == TYPE_IAP.SUBSCRIPTION) {
                subProductIdList.add(purchaseItem.itemId);
            }
        }
        Log.d(Tag, "syncPurchaseItemsToListProduct: listINAPId " + inAppProductIdList.size());
        Log.d(Tag, "syncPurchaseItemsToListProduct: listSubsId " + subProductIdList.size());
    }

    private void handlePurchase(PurchaseResult purchaseResult, String id) {
        boolean exists = false;
        Iterator<PurchaseResult> it = purchaseResultList.iterator();
        while (it.hasNext()) {
            PurchaseResult next = it.next();
            if (next.getProductId().contains(id)) {
                exists = true;
                purchaseResultList.remove(next);
                purchaseResultList.add(purchaseResult);
                break;
            }
        }
        if (!exists) {
            purchaseResultList.add(purchaseResult);
        }
    }

    private String handlePurchase(double price, String currency) {
        NumberFormat currencyFormat = NumberFormat.getCurrencyInstance();
        currencyFormat.setMaximumFractionDigits(0);
        currencyFormat.setCurrency(Currency.getInstance(currency));
        return currencyFormat.format(price);
    }

    @Deprecated
    private ArrayList<QueryProductDetailsParams.Product> handlePurchase(List<String> listId, String styleBilling) {
        ArrayList<QueryProductDetailsParams.Product> arrayList = new ArrayList<>();
        for (String str : listId) {
            arrayList.add(QueryProductDetailsParams.Product.newBuilder().setProductId(str).setProductType(styleBilling).build());
        }
        return arrayList;
    }

    public @interface TYPE_IAP {
        int PURCHASE = 1;
        int SUBSCRIPTION = 2;
    }
}