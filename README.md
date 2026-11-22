# UNIDash — Milestone 4 (Checkout & Real-Time VoIP)

One Android app with two roles, **Buyer** and **Seller**, using Firebase (Authentication + Realtime Database) and AWS S3 for photos.

Everything needed to run it is in this repository: Firebase config (`app/google-services.json`) and AWS config (`aws.properties`). No extra setup files are needed.

## Requirements

- **Android Studio 2026.1 or newer** (the project uses Android Gradle Plugin 9.4 and compile SDK 37; older versions cannot open it).
- **Android SDK Platform 37** (Android Studio offers to install it on first sync).
- An emulator or phone with **Android 7.0 (API 24) or newer** and internet access. Tested on a Pixel 6 emulator (API 37).

## Run it

1. Clone: `git clone https://github.com/Signaling-project/UNIDash.git`
2. Android Studio → **File → Open** → select the `UNIDash` folder → wait for **Gradle sync** to finish (the first sync downloads dependencies and can take a few minutes).
3. Pick an emulator/device and press **Run ▶**.
4. The app opens on **Choose Your Role**.

## Demo accounts

These already exist in the Firebase project, with shops, shop photos and products:

| Role | Email | Password |
|---|---|---|
| Seller (shop "Test Fresh Market") | `m3seller.unidash@example.com` | `M3test-Seller-4821` |
| Seller (shop "Test Green Grocer") | `m3seller2.unidash@example.com` | `M3test-Seller2-4821` |
| Buyer | `m3buyer.unidash@example.com` | `M3test-Buyer-4821` |

You can also create new accounts with **Create Account** (pick Buyer or Seller first).

## What to try

**Seller** — Continue as Seller → log in
- **My Products**: grid of the seller's products (photo, name, price, stock), with Edit and Delete.
- **Add Product**: pick a photo from **Gallery** or take one with the **Camera**, enter name, description, price and quantity → **Save Product** (bottom of the screen). The photo is compressed below 0.5 MB and uploaded to S3; the product is saved in Firebase.
- **Edit**: change name, price, quantity or photo → updates immediately for sellers and buyers.
- **Orders**: incoming orders in real time. Accept or Reject, then move each order through Preparing → Ready for Pickup or Delivering → Delivered. Rejecting returns the items to stock.

**Buyer** — Continue as Buyer → log in
- **Shops**: grid of shops with photos and names → tap a shop to see its products.
- **Products**: Add to Cart, then **+ / −** to change quantity (limited to available stock).
- **Cart**: choose **Pickup** or **Delivery**, see subtotal, delivery fee and total, then **Place Order**. A cart holds products from one shop at a time.
- **Orders**: live status, progress timeline, delivery details and price breakdown.

**Both roles**
- Swipe left or right between the main tabs.
- Tap the **phone icon** in the toolbar for VoIP calling. Use two real phones on the same Wi-Fi or hotspot, keep the call screen open on both, and enter the other phone's IP and port (default 5060).

## Project structure

| Path | Purpose |
|---|---|
| `app/src/main/java/com/example/unidash/Models.kt` | Data models: Buyer, Seller, Product, OrderItem, Cart, Order |
| `.../StoreRepository.kt` | Firebase paths and reads/writes (shops, products, carts, orders) |
| `.../S3Storage.kt`, `S3ImageLoader.kt`, `ImageUtils.kt` | S3 upload/download and image compression (< 0.5 MB) |
| `.../ShopsFragment.kt`, `ProductsFragment.kt`, `CartFragment.kt`, `BuyerOrdersFragment.kt` | Buyer screens |
| `.../SellerProductsFragment.kt`, `AddProductFragment.kt`, `SellerOrdersFragment.kt` | Seller screens |
| `.../MainActivity.kt`, `HomePagerFragment.kt` | Role-based bottom navigation, swipe tabs and role checks |
| `.../Checkout.kt`, `OrderWorkflow.kt`, `DeliveryLocation.kt` | Checkout validation, order status rules, distance-based fee |
| `.../NotificationHelper.kt`, `OrderNotificationWatcher.kt` | Order and stock notifications |
| `.../VoipEngine.kt`, `VoipFragment.kt`, `VoipViewModel.kt` | SIP/RTP calling and the call screen |
| `database.rules.json` | Firebase Realtime Database security rules. Publish this file after changing it (Firebase console → Realtime Database → Rules). |

## Troubleshooting

- **"Permission denied" / sign-in fails with a certificate error on the emulator**: some antivirus programs (e.g. Avast "HTTPS scanning") intercept secure connections and the emulator rejects them. Turn off HTTPS scanning, then restart the app.
- **Emulator stays black or frozen**: Device Manager → your device → ⋮ → **Cold Boot Now**.
