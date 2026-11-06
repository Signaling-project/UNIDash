# UNIDash — Milestone 3 Report: E-Commerce Engine

One Android app, two roles (Buyer / Seller), one shared Firebase Realtime Database, the existing AWS S3 bucket.

---

## A. Implementation summary

**Audit result (before changes):** Milestones 1–2 were complete and working: Firebase email auth, role selection, role check at login, `users/{uid}` records, profile editing, S3 profile photo upload/download (private bucket, accessed through the AWS Kotlin SDK). None of the Milestone 3 features existed: no store models, no products/orders/cart data, no shop/product/cart/order screens, no RecyclerViews, no role-specific navigation. The FAB showed a template placeholder action, and tapping the profile photo on the profile screens previewed an image that was never saved.

**What was built:**

- **Data models** (`Models.kt`): `Buyer`, `Seller`, `Product`, `OrderItem`, `Cart`, `Order`, plus `UserRole`, `OrderStatus` and `Money` helpers. All Firebase-compatible (mutable properties with defaults; computed values excluded from storage).
- **Firebase layer** (`StoreRepository.kt`): every path and write in one place, plus a lifecycle-aware `observe()` helper that removes listeners automatically when a screen is destroyed (no leaks, no duplicate listeners).
- **S3 layer** (`S3Storage.kt`): one shared S3 client for profile photos and product images, upload with a hard `< 500,000 bytes` check, download by key, URL ↔ key conversion. `S3ProfilePhotoManager` now delegates to it with the same object keys, so existing profile photos still load.
- **Image handling** (`ImageUtils.kt`, `S3ImageLoader.kt`): images are decoded with down-sampling, rotated using EXIF, and compressed until they are below 0.5 MB. Images in lists load from S3 with placeholders, an in-memory cache, and protection against recycled views showing the wrong image.
- **Buyer screens:** Shops grid → shop's Products grid (with Add to Cart and +/− quantity) → Cart (quantities, remove, clear, totals, Place Order). Also an "All Products" tab that lists every shop's products.
- **Seller screens:** My Products grid (Edit / Delete), Add/Edit Product (gallery or camera, S3 upload, validation), Incoming Orders (live, with Accept/Reject).
- **Navigation:** a bottom bar whose tabs depend on the role (Buyer: Shops · Products · Cart · Profile; Seller: My Products · Add Product · Orders · Profile). Login and session restore now open the role's home screen and clear the back stack.
- **Access control:** `MainActivity` checks the signed-in user's role from Firebase before showing any role-only screen and signs out anyone who doesn't match. Server-side enforcement is in `database.rules.json` (must be deployed — see section G).

**Design decisions and assumptions:**

- **Public shop list (`shops/{sellerUid}`):** buyers read this node instead of other users' private records (email, phone, address). It is refreshed whenever a seller opens My Products or saves their profile. **A seller registered before this update appears in Shops after they log in once.**
- **Shop name:** uses `shopName` if present, otherwise the seller's `name`. No new profile field was added.
- **Cart is stored in Firebase (`carts/{buyerUid}`)** so it survives app restarts and syncs live. A cart holds one shop only; adding from another shop asks before replacing the cart.
- **Placing an order re-checks live data:** each item must still exist, be available, and be in stock. If a price changed, the cart is updated and the buyer is asked to review it before ordering. The cart is cleared only after Firebase confirms the order was saved.
- **Delete removes the product record.** Orders keep their own copy of name, price and quantity, so past orders are unaffected. Product images are not deleted from S3, so order history stays intact.
- **A new image creates a new S3 key** (`product-images/{sellerId}/{productId}_{time}.jpg`), so the new URL is saved and shown immediately. The product keeps the same `productId`, so edits never duplicate it.
- **Stock is not decremented when an order is placed.** That is a Milestone 4 requirement ("Inventory Update"). Ordering more than the available stock is still blocked.
- **Accept/Reject** sets the status to `Preparing` / `Rejected`. The full status sequence is Milestone 4.

---

## B. Files

### New files
| File | Purpose |
|---|---|
| `app/src/main/java/.../Models.kt` | Buyer, Seller, Product, OrderItem, Cart, Order models + role/status constants + price helpers |
| `.../StoreRepository.kt` | Firebase paths, reads/writes for shops, products, carts, orders; `observe()` and `awaitResult()` helpers |
| `.../S3Storage.kt` | Shared S3 client: upload (< 0.5 MB enforced), download, URL/key helpers |
| `.../S3ImageLoader.kt` | Loads S3 images into ImageViews with cache + placeholder |
| `.../ImageUtils.kt` | Decode, EXIF-rotate, compress below 0.5 MB |
| `.../Adapters.kt` | RecyclerView adapters: shops, products, cart, seller products, orders |
| `.../ShopsFragment.kt` | Buyer: shops grid |
| `.../ProductsFragment.kt` | Buyer: product grid (one shop or all), add to cart, +/− |
| `.../CartFragment.kt` | Buyer: cart, totals, clear, place order |
| `.../SellerProductsFragment.kt` | Seller: own products grid, edit, delete |
| `.../AddProductFragment.kt` | Seller: add or edit product, gallery/camera, S3 upload |
| `.../SellerOrdersFragment.kt` | Seller: live incoming orders, accept/reject |
| `res/layout/fragment_item_list.xml` | Shared list screen (title, grid, loading, empty state) |
| `res/layout/fragment_cart.xml`, `fragment_add_product.xml` | Cart and product form screens |
| `res/layout/item_shop.xml`, `item_product.xml`, `item_seller_product.xml`, `item_cart.xml`, `item_order.xml` | List item cards |
| `res/menu/menu_buyer_nav.xml`, `menu_seller_nav.xml` | Role-specific bottom tabs |
| `res/drawable/ic_*.xml` (8) | Tab icons, delete icon, image placeholder |
| `res/values/ids.xml`, `values/integers.xml`, `values-w600dp/integers.xml` | Image tag id; grid columns (2 on phones, 3 on tablets) |
| `res/xml/file_paths.xml` | FileProvider paths for camera photos |
| `app/src/test/.../ModelsTest.kt` | Unit tests: Firebase serialization round-trips and cart math |
| `database.rules.json` | Recommended Realtime Database security rules (**not deployed**) |
| `MILESTONE3_REPORT.md` | This report |

### Modified files
| File | Change |
|---|---|
| `MainActivity.kt` | Removed placeholder FAB; added role-based bottom navigation and the role check for protected screens. Session restore unchanged. |
| `nav_graph.xml` | Added the 6 new screens and global actions; login/restore actions now open Shops / My Products and clear the back stack (same action IDs, so Login code is unchanged) |
| `activity_main.xml`, `content_main.xml` | Removed FAB; added BottomNavigationView |
| `AndroidManifest.xml` | Added FileProvider for camera capture |
| `S3ProfilePhotoManager.kt` | Delegates to `S3Storage` (same keys and URLs; public functions unchanged) |
| `EditProfileFragment.kt` | Uses shared `ImageUtils` (same < 0.5 MB compression, plus EXIF rotation and memory-safe decoding); refreshes the seller's shop card after saving |
| `BuyerFragment.kt`, `SellerFragment.kt` | Logout clears the back stack; tapping the photo opens Edit Profile (it used to show a preview that was never saved) |

| `app/google-services.json` | Now points to Firebase project `unidash-b8738` |
| `build.gradle.kts` (root) | Build output goes to `%TEMP%\UNIDash-build` when the project is inside OneDrive |

No changes to: AWS settings in `app/build.gradle.kts`, Login/Signup/RoleSelection code, Gradle dependencies.

---

## C. Firebase Realtime Database structure

```json
{
  "users": {
    "<uid>": {
      "name": "Sara", "email": "sara@example.com", "phone": "010...", "address": "Cairo",
      "role": "seller",
      "photoUrl": "https://<bucket>.s3.<region>.amazonaws.com/profile-photos/<uid>.jpg"
    }
  },
  "shops": {
    "<sellerUid>": {
      "uid": "<sellerUid>", "name": "Sara", "shopName": "", "role": "seller",
      "photoUrl": "https://<bucket>.s3.<region>.amazonaws.com/profile-photos/<sellerUid>.jpg"
    }
  },
  "products": {
    "<productId>": {
      "productId": "<productId>", "sellerId": "<sellerUid>",
      "productName": "Milk 1L", "description": "Full cream", "category": "Dairy",
      "price": 32.5, "quantity": 20, "availability": true,
      "imageUrl": "https://<bucket>.s3.<region>.amazonaws.com/product-images/<sellerUid>/<productId>_1731000000000.jpg",
      "timestamp": 1731000000000
    }
  },
  "carts": {
    "<buyerUid>": {
      "buyerId": "<buyerUid>", "sellerId": "<sellerUid>", "sellerName": "Sara",
      "items": {
        "<productId>": { "productId": "<productId>", "productName": "Milk 1L", "price": 32.5,
                         "quantity": 2, "subtotal": 65.0, "imageUrl": "https://..." }
      }
    }
  },
  "orders": {
    "<orderId>": {
      "orderId": "<orderId>",
      "buyerId": "<buyerUid>", "buyerName": "Omar",
      "sellerId": "<sellerUid>", "sellerName": "Sara",
      "items": [
        { "productId": "<productId>", "productName": "Milk 1L", "price": 32.5,
          "quantity": 2, "subtotal": 65.0, "imageUrl": "https://..." }
      ],
      "totalPrice": 65.0,
      "orderDate": 1731000000000,
      "orderStatus": "Waiting for Seller Approval"
    }
  }
}
```

IDs: users and sellers use their Firebase Auth UID; products and orders use Firebase `push()` keys (unique, time-ordered). Existing `users` records are untouched. The profile photo field stays `photoUrl`, as in Milestone 2.

---

## D. AWS S3 integration

- **Bucket and credentials:** unchanged. They are read from the git-ignored `aws.properties` into `BuildConfig`, as in Milestone 2. No new bucket, and no credentials in source code.
- **Upload:** the seller picks a photo from the gallery or takes one with the camera. `ImageUtils` down-samples it, rotates it upright, and lowers JPEG quality (then size) until it is **below 500,000 bytes**. `S3Storage.uploadImage` checks the size again before calling `PutObject`. Nothing over the limit can be uploaded.
- **Key/URL:** `product-images/{sellerId}/{productId}_{timestamp}.jpg` → `https://{bucket}.s3.{region}.amazonaws.com/{key}`, saved as `imageUrl` in `products/{productId}`.
- **Retrieve:** the bucket is private (as in M2), so list images are downloaded with the S3 SDK (`GetObject`, key parsed from the saved URL), then decoded and cached in memory.
- **Update:** a new image is uploaded under a new key. The product record is overwritten in place (same `productId`) with the new URL, so every screen shows the new image right away.
- **Security note:** the AWS keys end up inside the APK through `BuildConfig`, so anyone with the APK can extract them. The course requires the app to use the team credentials directly, so this was kept. For production, use Amazon Cognito or a backend that issues pre-signed URLs, and scope the IAM user to this bucket only.

---

## E. Buyer functionality

| Requirement | Where | Status |
|---|---|---|
| Shops in a RecyclerView grid with photo + name, live from Firebase, sellers only | `ShopsFragment` (`shops/` node, role filtered) | Implemented, not run on device |
| Tap a shop → its products (sellerId passed) | nav arg `sellerId` | Implemented, not run on device |
| Products grid: image, name, price, stock; only available, in-stock products | `ProductsFragment` | Implemented, not run on device |
| Add to Cart, +/−, no negatives, cannot exceed stock | `ProductAdapter` + checks | Implemented, not run on device |
| Cart: images, names, unit price, qty, subtotal, total, +/−, remove, clear | `CartFragment` | Implemented; total/subtotal math **unit-tested** |
| One shop per cart | dialog before replacing cart | Implemented, not run on device |
| Place order: saved with buyer/seller UIDs, items, prices, total, status "Waiting for Seller Approval"; cart cleared only after save; success/failure feedback | `CartFragment.placeOrder` | Implemented; Order serialization **unit-tested** |
| Profile (M2) | `BuyerFragment` / `EditProfileFragment` | Preserved |

## F. Seller functionality

| Requirement | Where | Status |
|---|---|---|
| My Products grid: image, name, price, quantity; only own products | `SellerProductsFragment` (`orderByChild("sellerId")`) | Implemented, not run on device |
| Edit name, description, price, quantity, image; same record updated | `AddProductFragment` (edit mode) | Implemented, not run on device |
| Add product: dedicated screen, gallery/camera, S3 upload, validation (name, price > 0, qty ≥ 0, image required, < 0.5 MB) | `AddProductFragment` | Implemented, not run on device |
| Delete with confirmation; buyers stop seeing it | `SellerProductsFragment.confirmDelete` | Implemented, not run on device |
| Cannot edit/delete another seller's product | client checks + `database.rules.json` | Client side implemented; rules must be deployed |
| Live incoming orders, accept/reject | `SellerOrdersFragment` | Implemented, not run on device |
| Profile (M2) | `SellerFragment` / `EditProfileFragment` | Preserved |

---

## G. Testing results

- **Build:** `assembleDebug` — **BUILD SUCCESSFUL** with the real Firebase and AWS configuration.
- **Firebase project:** the app now uses **`unidash-b8738`** (`app/google-services.json` was replaced; the old `unidash-43bf4` config is in git history). Email/Password sign-in is enabled and the rules from `database.rules.json` are published there.
- **End-to-end test on the Pixel 6 emulator (Android 17 / API 37), 7 Nov 2026 — all passed, no app crashes in the log:**

  | Step | Result |
  |---|---|
  | Seller sign-up → lands on My Products; empty states for My Products and Orders | ✅ |
  | Add Product with a camera photo → compressed, uploaded to S3 bucket `basmallah`, saved to Firebase, image downloaded back into the grid | ✅ |
  | Edit price 32.50 → 30.00 and quantity 5 → 4 → same card updated, no duplicate | ✅ |
  | Buyer sign-up → Shops grid lists both sellers (shop sync + rules work) | ✅ |
  | Shop → products show the edited price and stock | ✅ |
  | Add to Cart → stepper; + disabled at the stock limit (4); − works | ✅ |
  | Cart: unit price 30.00 × 3 = subtotal 90.00, total 90.00 | ✅ |
  | Place Order → "Order placed" dialog, status "Waiting for Seller Approval", cart emptied | ✅ |
  | Seller Orders shows "Order from Test Buyer — 3 × Fresh Milk — EGP 90.00" | ✅ |
  | Accept → status "Preparing" | ✅ |
  | Delete with confirmation → removed from My Products and from the buyer's shop; past order still shown | ✅ |
  | All Products tab, Cart, Buyer/Seller Profile, Logout back to role selection | ✅ |

- **Second emulator run (same day), all passed:**

  | Step | Result |
  |---|---|
  | Add Product using **Gallery** (Android photo picker) → uploaded to S3, saved | ✅ |
  | Second seller ("Test Green Grocer") adds a product; buyer sees both shops | ✅ |
  | Cart has shop A item, add shop B item → **"Start a new cart?"** dialog; **Cancel** keeps cart A | ✅ |
  | Same dialog → **Start new cart** → cart holds only shop B's item | ✅ |
  | **Clear Cart** → "Clear cart?" confirmation → cart empty | ✅ |
  | New order (2 × 20.00 = 40.00) → seller 2 **Reject** → status "Rejected", buttons hidden | ✅ |
  | Each seller sees only their own orders | ✅ |

- **Still not exercised:** the cart's remove (trash) icon, the price-changed check at checkout, changing a product's image, two devices open at the same time, and a deliberate rules violation. The code for these is in place; see section I.
- **Unit tests:** 8/8 pass. `ModelsTest` round-trips Product, Cart, Order and Seller through Firebase's own `CustomClassMapper` (the code behind `setValue` / `getValue`), confirms computed fields are not stored and whole-number prices load correctly, and checks subtotal/total math.
- **Problems found and fixed during the build:**
  - The sandbox couldn't download new libraries. Fixed by using RecyclerView from Material (already a dependency) and Android's built-in `android.media.ExifInterface` (API 24+), so **no Gradle dependency changes were needed**.
  - OneDrive turned files in `app/build` into cloud placeholders ("Cannot snapshot … not a regular file"). Fixed in the root `build.gradle.kts`: when the project is inside OneDrive, build output goes to `%TEMP%\UNIDash-build`.
  - The emulator couldn't reach Firebase because **Avast's HTTPS scanning** replaced Google's certificates. Fixed on the laptop by turning off Avast → Web Shield → HTTPS scanning (not a code change).
- Android Lint was not run (needs downloads the sandbox blocked).
- **Setup notes for teammates:**
  1. `aws.properties` (project root) holds the real AWS keys. Git ignores it, so each teammate needs their own copy. **The keys were shared in a chat while setting this up, so rotate them** (IAM → user → Security credentials → create new key, delete old) and update `aws.properties`.
  2. Accounts from Milestones 1–2 were in `unidash-43bf4`; in `unidash-b8738` users register fresh.
  3. A seller appears in Shops after logging in once.

---

## H. Milestone 3 compliance checklist (from the PDF)

| # | PDF requirement | Status |
|---|---|---|
| 1 | Core data models (Seller, Buyer, Product, Order, …) correctly structured and synchronized between Firebase and S3 | **COMPLETED AND VERIFIED** (unit tests + emulator run) |
| 2a | Buyer: Shops view in a RecyclerView grid with photos and names | **COMPLETED AND VERIFIED** (shop photo shows a placeholder until the seller uploads a profile photo) |
| 2b | Buyer: Products fragment, dynamic grid with photos and names; add to cart; increase/decrease | **COMPLETED AND VERIFIED** |
| 2c | Buyer: Cart — review items, total price, clear cart, place order | **COMPLETED AND VERIFIED** (review, total, Clear Cart, place order, one-shop-per-cart dialog) |
| 2d | Products fetched and displayed correctly from the database | **COMPLETED AND VERIFIED** |
| 3a | Seller: Products fragment, own items in a grid with photos and names | **COMPLETED AND VERIFIED** |
| 3b | Seller: edit items instantly (quantity, price, name, image) | **COMPLETED AND VERIFIED** for price/quantity; image change IMPLEMENTED BUT NOT VERIFIED |
| 3c | Seller: Add fragment with image from camera/gallery uploaded to S3 | **COMPLETED AND VERIFIED** (Camera and Gallery) |
| 3d | Data added by the seller immediately available to the buyer | **COMPLETED AND VERIFIED** (new/edited/deleted product seen by the buyer) |
| 4 | Every uploaded photo < 0.5 MB | **COMPLETED AND VERIFIED** (compressed before upload; upload refuses ≥ 500,000 bytes) |
| — | Two separate apps (PDF wording) | Intentionally **one app with two roles**, as you required |
| Sub. 1 | Code on GitHub | Pushed with this commit |
| Sub. 2–4 | Firebase screenshot, S3 screenshot, demo video | NOT COMPLETED — take them from the Firebase console, the S3 console and a screen recording |

---

## I. Manual testing steps

Before you start: put `aws.properties` in the project root, publish suitable rules (section G), then run the app from Android Studio. Use two emulators/devices for the live-sync checks, or one device and log in/out.

1. **Register a Buyer:** Continue as Buyer → Sign Up → name/email/password → back at Login.
2. **Register a Seller:** back → Continue as Seller → Sign Up with a different email.
3. **Log in as Seller** → you land on **My Products** ("You have no products yet"). Bottom tabs: My Products · Add Product · Orders · Profile.
4. Optional: Profile → Edit Profile → choose a photo → Save (becomes the shop photo).
5. **Add a product:** Add Product tab → Gallery (or Camera) → see "Image ready (xxx KB)" (must be < 500 KB) → name "Milk", price `32.5`, quantity `5` → Save Product → back on My Products with the new card and image.
6. **Validation:** try an empty name, price `0`, no image → each is rejected with a message.
7. **Verify in Firebase:** `products/<id>` has `sellerId` = the seller's UID and `imageUrl`; `shops/<sellerUid>` exists. **Verify in S3:** `product-images/<sellerUid>/<productId>_<time>.jpg` exists with size < 500 KB.
8. **Log out** (Profile → Logout) → you return to role selection, and Back does not reopen the seller's screens.
9. **Log in as Buyer** → you land on **Shops**. Tabs: Shops · Products · Cart · Profile.
10. **Browse:** tap the seller's shop → "Milk" shows with image, price, "In stock: 5".
11. **Add to cart:** Add to Cart → becomes `− 1 +`. Tap + until 5; + then becomes disabled (stock limit). Tap − down to 0 → item leaves the cart.
12. **Cart tab:** check the unit price, quantity, subtotal (= price × qty) and total. Test +, −, the remove icon, and Clear Cart (asks for confirmation).
13. **Place Order** with items in the cart → "Order placed" dialog → cart becomes empty. In Firebase, `orders/<id>` has buyerId, sellerId, items, totalPrice and orderStatus "Waiting for Seller Approval".
14. **Log out → log in as Seller → Orders tab** → the order appears with the buyer's name, items and total. Tap Accept → status becomes "Preparing".
15. **Live sync (two devices):** buyer keeps the shop open; seller edits Milk's price → the buyer's card updates without refreshing. Seller lowers the quantity to 0 or turns off "Available for buyers" → the product disappears for the buyer.
16. **Edit image:** seller → Edit → new photo → Save → My Products shows the new image; Firebase `imageUrl` is the new key; the same `productId` (no duplicate).
17. **Delete:** seller → trash icon → confirm → gone from My Products and from the buyer's shop. Past orders still show it.
18. **One shop per cart:** with Shop A items in the cart, add a product from Shop B → "Start a new cart?" dialog.
19. **Price change before ordering:** add an item, have the seller change its price, then Place Order → "Some prices changed…" and the cart shows the new price.
20. **Role protection:** a buyer account can't reach seller screens (and vice versa). With the rules deployed, a buyer's write to `products/` is denied.
