# Screen Wording Index

What each gig app really says on screen, so the readers in `capture/parsers` and `OfferStateTracker.kt`
match real wording. Last checked: **December 27, 2026**.

- **Seen** = transcribed from a screenshot (help page, store listing, or a driver).
- **Text** = named in the app's own help page; the full screen was not shown.
- **Guide** = from a driver blog; may be older than the current app.
- **Needed** = no reliable source yet. Do not guess; get a driver screenshot.

Never add customer names, addresses, or phone numbers here. Seen and Text wording from store
listings and help pages is mostly iOS; the Android app can differ.

## DoorDash (Dasher)

| Screen | Wording | Status |
|---|---|---|
| Offer | `Decline` · `$11.00` `Guaranteed` or `Guaranteed (incl. tips)` · `2.9 mi` · `Deliver by 8:22 PM` · `Pickup` / `Restaurant pickup` · store · `Customer dropoff` · `Accept` + countdown | Seen [1][2] |
| Priority offer | `High pay order!` / `High paying order!` · `Your Platinum level gave you priority for this order.` | Seen [2][3] |
| Added order | `+$7.75` `Guaranteed` · `Additional 2.8 mi` · `Add to route` | Seen [2] |
| Arrive / navigate | `Slide upon arrival` | Text [4] |
| Drop-off | `Delivery for` · `Leave it at the door` · `Complete delivery steps` · `$5.00 this order` · `$0.00 this dash` | Seen [5] |
| Drop-off photo | `No-contact delivery` · `Take a photo` · `Complete delivery` · `Handed order directly to customer` | Seen [5] |
| Help menu | `Issue with store` · `I have an issue` · `Safety issues` | Seen [6] |
| Long wait | `Order has long wait time` · `Resolution options` · `Unassign with no pay` or `Worry-free unassign with no pay` · `Your Completion Rate will not be affected.` · `Unassign order` or `Continue` | Seen [6], driver |
| Regular unassign | `Confirm your unassign` · `You would be unassigning from:` · `Confirm Unassign` · `Exit` | Seen, driver |
| Safety unassign | `You were unassigned from the order to keep you safe from verbal abuse in chat` · `You'll receive half pay, which is $14.00.` | Seen [7] |
| Canceled (safety) | `This order was canceled` · `Half pay` · `Ratings` `None impacted` | Seen, driver |
| Canceled (customer issue) | `This order is being canceled due to a customer issue` · `You will receive half pay for this order.` | Seen, driver |
| Dash recap | `Dash Summary` · `$53.00` · `Weekly goal` · `Total online time` `1 hr 2 min` · `Offers accepted` `3 out of 3` · `Done` | Seen [8] |
| Weekly summary | `Earnings` · `This week` `$82.60` · `Active 9 hrs 46 min` · `Dashed 10 hrs 4 min` · `Earnings history` | Seen [8] |
| Ratings | `Acceptance rate` · `Completion rate` · `Customer rating` · `On time or early` · `Deliveries last 30 days` · `Lifetime deliveries` | Seen [3] |
| Overall rating (pilot) | Adds quality rate and a total score | Text [9] |
| After `Confirm Unassign` | | **Needed** |
| Store-canceled order | | **Needed** |

Rule: if a customer or merchant cancels, "it will not affect your completion rate" [30].

## Uber Eats (Uber Driver)

| Screen | Wording | Status |
|---|---|---|
| Offer | `Delivery` · `Exclusive` · `$12.34` · `Expected tip included` / `Includes expected tip` · `4 min (2.2 mi) total` · store · area · `Accept` | Seen [10] |
| Navigation | `1.2 miles` street · `4 min` `1.3 mi` · `Pickup Pizza Shop` | Seen [10] |
| Weekly earnings | `Earnings` · date range · `$645.99` · `Online` `23h 32m` · `Trips` · `Points` · `See details` · `Balance:` · `Cash out` | Seen [10] |
| Badges | `Exclusive` (with `Accept`) · `Guaranteed` (tip protected) | Guide [23] |
| Trip Radar | `Trip Radar` · `New Offers` · `Radar` · `$4.05` · `includes expected tip` · `33 min (5.0 mi) total` · `All caught up`; button `Match` | Guide, 2023 screenshot [24], [23] |
| Pickup / drop-off | `Navigate` · `Start Trip` · `Complete Trip` (swipe) | Guide, 2021 [25] |
| Cancel reason | `Excessive wait time` | Guide [26] |
| Canceled by customer or store | A pop-up appears; exact wording unknown | **Needed** |
| Ratings | Acceptance rate and cancellation rate, last 100 requests; Trip Radar does not count toward acceptance | Guide [23] |
| Added order, drop-off steps, trip recap | | **Needed** |

## Instacart (Shopper)

| Screen | Wording | Status |
|---|---|---|
| Batch offer | `$32.90` · `$22.90 batch earnings + $10 tip` · `Earnings estimate` · `1 full service order` · `32 items (37 units)` · `4.1 miles` · `Heavy order pay included` · `Slide to accept` | Seen [11] |
| Batch offer (help page) | `$13.89` · `Est. 5.8mi` · `1 Shop & Deliver` · `Accept` | Seen [12] |
| Batch list | `12 available batches` | Seen [11] |
| Shopping | `To-Do` · `In Review` · `Done` | Seen [11] |
| Weekly earnings | `Current balance` · `Batch earnings` · `Batch pay` · `Final tips` · `Pending tips` · `Weekly earnings` · `Current week` | Seen [11][12] |
| Added order, drop-off, cancel batch, customer canceled, batch summary, ratings | | **Needed** |

## Grubhub (Grubhub for Drivers)

| Screen | Wording | Status |
|---|---|---|
| Offer | `Reject` · `Food delivery` · store · `$18.78` · `$13.58 + $5.20 tip` · `2.1` `miles` · `34` `minutes` · `$8.94` `per mile` · `Accept` `:57` | Seen [13] |
| Waiting | `Tasks` · `Taking offers` · `No upcoming tasks` | Seen [13] |
| Offer (other layout) | `New offer` · store · address · `8 mi total` `$9.68` · `Accept offer` · `Reject offer` | Guide, screenshot [27] |
| Reject reasons | `Offer is just too low` · `Offer too low for distance` · `Delivery address too far` · `I'm on another job` | Guide, screenshot [27] |
| Go online / offline | `Ready to deliver?` · `Done for now?` · `Unavailable` · `Taking offers` | Guide, screenshot [27] |
| Pickup | `Arrived` · `Get order` · `Leaving` · `There's a problem` | Text [28]; Guide, screenshot [27] |
| Unassign | `There's a problem` > `What's the problem?` > `I can't deliver this order` > `Why can't you deliver this order?` > reason | Guide, screenshot [27] |
| Canceled | Partial pay may apply before pickup; full offer after pickup. Screen wording unknown | **Needed**; rule [29] |
| Earnings | `Delivery pay` · `Tips` · `GH contribution` · `Adjustment pay` · `Mission pay` · `Acceptance rate` | Guide, screenshot [27] |
| Shopping | `Shopping list` · `To Do` `Pending` `Done` · `Done shopping` · `There's a problem` | Seen [13] |
| Ratings | Offer Commitment Rate · On-time Arrival at Merchant Rate · Schedule Commitment Rate; levels Partner, Pro, Premier | Text [14] |
| Added order, drop-off, after an unassign, delivery recap | | **Needed** |

## Walmart Spark

| Screen | Wording | Status |
|---|---|---|
| Offer | `Just for you` (round robin, with timer) · first come, first serve · `ACCEPT` · `Reject` | Text [15] |
| Trip details | `Estimated Total` · `Delivery` · `Extra Earnings` · `3 stops` · `3.7 miles` · `35 mins` · `curbside pickup` | Seen [16] |
| Pickup | `START TRIP` · `NAVIGATE` · `PICKUP NOTES` · `CONFIRM ARRIVAL` · `My Parking Spot` · `START SCANNING LABELS` · `START DELIVERY` | Text [17] |
| Shopping | `START SHOPPING` · `CAN'T FIND ITEM` · `You're done shopping!` · `Exit Pass` · `I'VE LEFT THE STORE` | Text [18] |
| Drop-off | `AT DROP-OFF LOCATION` · `CONFIRM DROP-OFF` · `COMPLETE DROP-OFF` (passcode) | Text [19] |
| Cancel | `Cancel trip` · `Cancel Current Trip` · reason · `Continue` · `Cancel trip` | Text [20] |
| Trip changed | Trip Update notification; pay, stops, miles, or items can change | Text [20] |
| Return | `Delivery Issues` · `SUBMIT` · `CODE CONFIRMED` · `COMPLETE RETURN` | Text [21] |
| Earnings | `Confirmed Earnings` · week range · trip receipts | Text [22] |
| Real offer card, after a cancel, store or customer cancel, My Metrics screen | | **Needed** |

## Not wired up yet

- Dash Summary, weekly earnings, and ratings screens are recognized as "not an offer" only. They are not imported.
- Half pay on canceled orders is not recorded.
- Spark trip updates do not change the logged offer.

## Sources

Uber's delivery help pages and Grubhub's support center refuse automated reading, so they were not used.

1. https://help.doordash.com/en-au/dashers/article/redesigned-accept-modal
2. https://dasher.doordash.com/en-ca/blog/batched-offers-explained
3. https://help.doordash.com/en-us/dashers/article/dasher-rewards-program-pilot
4. https://dasher.doordash.com/en-ca/blog/how-to-use-dasher-app
5. https://help.doordash.com/en-nz/dashers/article/dasher-no-contact-delivery-requests
6. https://help.doordash.com/en-us/dashers/article/how-can-i-unassign-myself-from-an-order
7. https://help.doordash.com/en-au/dashers/article/safechat
8. https://dasher.doordash.com/en-us/blog/earnings-goal-tracker
9. https://help.doordash.com/en-ca/dashers/article/overall-dasher-rating
10. https://apps.apple.com/us/app/id1131342792
11. https://apps.apple.com/us/app/id1454056744
12. https://company.instacart.com/en-us/shoppers/shopper-earnings
13. https://apps.apple.com/us/app/id1452071632
14. https://driver.grubhub.com/?p=1036
15. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/pmpzf3r7s7-understanding-offer-types
16. https://apps.apple.com/us/app/id1483998235
17. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/8rm6c03tzi-picking-up-a-curbside-order
18. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/el2mg4pv0m-shopping-delivery-overview
19. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/eguasqm9e4-delivering-an-order
20. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/vm7xk7sft5-canceling-trips-and-trip-updates
21. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/7umrkeyi67-returning-an-order
22. https://sparkdriverapp-walmart.helpdocs.io/l/en/article/m42drex3qj-navigating-the-earnings-tab
23. https://www.driverpal.app/blog/read-uber-eats-offer-card/
24. https://financialpanther.com/uber-eats-trip-radar/
25. https://www.courierhacker.com/food-delivery/complete-guide-on-how-to-deliver-with-uber-eats/
26. https://www.driverpal.app/blog/paid-for-cancelled-delivery-order/
27. https://www.yourgigeconomist.com/grubhub-drivers.html
28. https://driver.grubhub.com/delivery-app/
29. https://driver.grubhub.com/faq/
30. https://help.doordash.com/en-us/dashers/article/time-earnings-mode
