// Protocol dictionary v1: common expense words/phrases, each sent as an 8-bit index
// (13 bits with its escape symbol) instead of 5 bits per letter.
//
// FROZEN FOR WIRE VERSION 1. Never reorder, remove or edit entries: index N must
// mean the same thing forever. New words go in a new protocol version's table.
// Max 256 entries. All lowercase, single spaces, letters/digits only.

export const DICTIONARY_V1: readonly string[] = [
  // food & drink
  'dinner', 'lunch', 'breakfast', 'snacks', 'coffee', 'tea', 'chai', 'ice cream',
  'pizza', 'burger', 'biryani', 'momos', 'juice', 'drinks', 'beer', 'party',
  'cake', 'dessert', 'sweets', 'maggi', 'sandwich', 'dosa', 'thali', 'samosa',
  'paneer', 'chicken', 'fruits', 'vegetables', 'milk', 'bread', 'eggs', 'water',
  'groceries', 'zomato', 'swiggy', 'blinkit', 'zepto', 'bigbasket', 'instamart', 'dominos',
  'kfc', 'mcdonalds', 'starbucks', 'restaurant', 'cafe', 'canteen', 'mess', 'tiffin',
  'food', 'order', 'chocolate', 'pani puri', 'chaat', 'noodles', 'rolls', 'shawarma',
  // transport
  'cab', 'uber', 'ola', 'rapido', 'auto', 'taxi', 'metro', 'bus',
  'train', 'flight', 'petrol', 'diesel', 'fuel', 'toll', 'parking', 'fastag',
  'rickshaw', 'bike', 'car', 'ride', 'tickets', 'ticket', 'travel', 'trip',
  // home & bills
  'rent', 'electricity', 'wifi', 'internet', 'broadband', 'gas', 'cylinder', 'maid',
  'cook', 'cleaning', 'laundry', 'repair', 'furniture', 'society', 'maintenance', 'bill',
  'recharge', 'mobile', 'dth', 'netflix', 'prime', 'hotstar', 'spotify', 'youtube',
  'subscription', 'deposit', 'water bill', 'electricity bill',
  // fun & shopping
  'movie', 'movies', 'pvr', 'shopping', 'amazon', 'flipkart', 'myntra', 'clothes',
  'shoes', 'gift', 'birthday', 'hotel', 'stay', 'airbnb', 'oyo', 'booking',
  'resort', 'entry', 'game', 'games', 'bowling', 'gym', 'sports', 'match',
  'concert', 'club', 'outing', 'picnic',
  // health & study
  'medicine', 'medicines', 'doctor', 'hospital', 'pharmacy', 'fees', 'fee', 'books',
  'stationery', 'print', 'xerox', 'courier',
  // money words
  'loan', 'borrowed', 'returned', 'advance', 'share', 'split', 'settle', 'payment',
  'cash', 'upi', 'paid', 'half', 'total', 'balance', 'refund', 'tip',
  // glue words
  'for', 'and', 'the', 'of', 'with', 'to', 'at', 'in',
  'my', 'your', 'our', 'from', 'on', 'day', 'night', 'week',
  'month', 'office', 'college', 'hostel', 'pg', 'flat', 'room', 'home',
  // places
  'goa', 'manali', 'delhi', 'mumbai', 'bangalore', 'pune', 'chennai', 'hyderabad',
  'kolkata', 'jaipur', 'rishikesh', 'shimla', 'kerala', 'udaipur', 'ladakh', 'kasol',
];

export const DICTIONARY_INDEX: ReadonlyMap<string, number> = new Map(DICTIONARY_V1.map((w, i) => [w, i]));

/** Longest phrase length in words, used by the greedy matcher. */
export const DICTIONARY_MAX_WORDS = Math.max(...DICTIONARY_V1.map((w) => w.split(' ').length));

// Currency table v1. Index 0 (INR) is the default and is never sent.
// FROZEN FOR WIRE VERSION 1, append-only in later versions.
export const CURRENCIES_V1: readonly string[] = [
  'INR', 'USD', 'EUR', 'GBP', 'AED', 'SGD', 'THB', 'JPY', 'AUD', 'CAD', 'CHF', 'CNY',
  'HKD', 'IDR', 'LKR', 'MYR', 'NPR', 'BDT', 'SAR', 'QAR', 'OMR', 'KWD', 'BHD', 'NZD',
  'ZAR', 'VND', 'PHP', 'KRW', 'TRY', 'MVR', 'BTN', 'MUR', 'EGP', 'KES', 'RUB', 'BRL',
  'MXN', 'SEK', 'NOK', 'DKK', 'PLN', 'CZK', 'HUF', 'ILS', 'TWD', 'PKR',
];

export const CURRENCY_INDEX: ReadonlyMap<string, number> = new Map(CURRENCIES_V1.map((c, i) => [c, i]));
