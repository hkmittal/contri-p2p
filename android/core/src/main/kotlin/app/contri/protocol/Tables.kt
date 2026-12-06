package app.contri.protocol

/**
 * Protocol dictionary and currency tables, v1. FROZEN: generated from src/dictionary.ts.
 * Never reorder or edit: index N must mean the same thing forever.
 */
object Tables {
    val DICTIONARY_V1: List<String> = listOf(
        "dinner", "lunch", "breakfast", "snacks", "coffee", "tea", "chai", "ice cream",
        "pizza", "burger", "biryani", "momos", "juice", "drinks", "beer", "party",
        "cake", "dessert", "sweets", "maggi", "sandwich", "dosa", "thali", "samosa",
        "paneer", "chicken", "fruits", "vegetables", "milk", "bread", "eggs", "water",
        "groceries", "zomato", "swiggy", "blinkit", "zepto", "bigbasket", "instamart", "dominos",
        "kfc", "mcdonalds", "starbucks", "restaurant", "cafe", "canteen", "mess", "tiffin",
        "food", "order", "chocolate", "pani puri", "chaat", "noodles", "rolls", "shawarma",
        "cab", "uber", "ola", "rapido", "auto", "taxi", "metro", "bus",
        "train", "flight", "petrol", "diesel", "fuel", "toll", "parking", "fastag",
        "rickshaw", "bike", "car", "ride", "tickets", "ticket", "travel", "trip",
        "rent", "electricity", "wifi", "internet", "broadband", "gas", "cylinder", "maid",
        "cook", "cleaning", "laundry", "repair", "furniture", "society", "maintenance", "bill",
        "recharge", "mobile", "dth", "netflix", "prime", "hotstar", "spotify", "youtube",
        "subscription", "deposit", "water bill", "electricity bill", "movie", "movies", "pvr", "shopping",
        "amazon", "flipkart", "myntra", "clothes", "shoes", "gift", "birthday", "hotel",
        "stay", "airbnb", "oyo", "booking", "resort", "entry", "game", "games",
        "bowling", "gym", "sports", "match", "concert", "club", "outing", "picnic",
        "medicine", "medicines", "doctor", "hospital", "pharmacy", "fees", "fee", "books",
        "stationery", "print", "xerox", "courier", "loan", "borrowed", "returned", "advance",
        "share", "split", "settle", "payment", "cash", "upi", "paid", "half",
        "total", "balance", "refund", "tip", "for", "and", "the", "of",
        "with", "to", "at", "in", "my", "your", "our", "from",
        "on", "day", "night", "week", "month", "office", "college", "hostel",
        "pg", "flat", "room", "home", "goa", "manali", "delhi", "mumbai",
        "bangalore", "pune", "chennai", "hyderabad", "kolkata", "jaipur", "rishikesh", "shimla",
        "kerala", "udaipur", "ladakh", "kasol",
    )

    val CURRENCIES_V1: List<String> = listOf(
        "INR", "USD", "EUR", "GBP", "AED", "SGD", "THB", "JPY", "AUD", "CAD", "CHF", "CNY",
        "HKD", "IDR", "LKR", "MYR", "NPR", "BDT", "SAR", "QAR", "OMR", "KWD", "BHD", "NZD",
        "ZAR", "VND", "PHP", "KRW", "TRY", "MVR", "BTN", "MUR", "EGP", "KES", "RUB", "BRL",
        "MXN", "SEK", "NOK", "DKK", "PLN", "CZK", "HUF", "ILS", "TWD", "PKR",
    )

    val DICTIONARY_INDEX: Map<String, Int> = DICTIONARY_V1.withIndex().associate { (i, w) -> w to i }
    val DICTIONARY_MAX_WORDS: Int = DICTIONARY_V1.maxOf { it.split(" ").size }
    val CURRENCY_INDEX: Map<String, Int> = CURRENCIES_V1.withIndex().associate { (i, c) -> c to i }
}
