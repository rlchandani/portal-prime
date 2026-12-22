/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * Well-known cities that share another city's time zone, so the tz data has no name for them (Seattle is in
 * America/Los_Angeles). The Portal's own data covers every zone city and country; this list only adds names. A city
 * found here names its clock. Smaller places come from the online search.
 */
internal object WorldClockCities {
  val byZone: Map<String, List<String>> = mapOf(
      "America/Los_Angeles" to "Seattle|San Francisco|San Diego|San Jose|Oakland|Sacramento|Portland|Las Vegas|Cupertino",
      "America/Denver" to "Salt Lake City|Albuquerque|Colorado Springs|El Paso|Boulder",
      "America/Chicago" to "Houston|Dallas|Austin|San Antonio|New Orleans|Nashville|Minneapolis|Milwaukee|Kansas City|" +
          "St. Louis|Memphis|Oklahoma City|Omaha",
      "America/New_York" to "Boston|Philadelphia|Washington DC|Atlanta|Miami|Orlando|Tampa|Pittsburgh|Charlotte|Raleigh|" +
          "Baltimore|Cleveland|Columbus|Cincinnati|Buffalo",
      "America/Toronto" to "Ottawa|Montreal|Quebec City|Hamilton",
      "America/Edmonton" to "Calgary",
      "America/Vancouver" to "Victoria",
      "America/Mexico_City" to "Guadalajara|Puebla",
      "America/Sao_Paulo" to "Rio de Janeiro|Brasilia|Belo Horizonte|Curitiba|Porto Alegre",
      "America/Bogota" to "Medellin|Cali|Cartagena",
      "Europe/London" to "Manchester|Birmingham|Glasgow|Edinburgh|Liverpool|Leeds|Bristol|Cardiff|Belfast|Newcastle|" +
          "Sheffield|Nottingham|Brighton|Oxford|Cambridge",
      "Europe/Dublin" to "Cork|Galway|Limerick",
      "Europe/Berlin" to "Munich|Frankfurt|Hamburg|Cologne|Stuttgart|Dusseldorf|Leipzig|Dresden|Hanover|Nuremberg",
      "Europe/Paris" to "Lyon|Marseille|Nice|Bordeaux|Toulouse|Nantes|Lille|Strasbourg",
      "Europe/Madrid" to "Barcelona|Valencia|Seville|Malaga|Bilbao",
      "Europe/Rome" to "Milan|Naples|Florence|Venice|Turin|Bologna|Genoa|Palermo",
      "Europe/Amsterdam" to "Rotterdam|The Hague|Utrecht|Eindhoven",
      "Europe/Brussels" to "Antwerp|Ghent|Bruges",
      "Europe/Zurich" to "Geneva|Basel|Bern|Lausanne",
      "Europe/Vienna" to "Salzburg|Graz|Innsbruck",
      "Europe/Lisbon" to "Porto|Faro",
      "Europe/Warsaw" to "Krakow|Gdansk|Wroclaw|Poznan",
      "Europe/Stockholm" to "Gothenburg|Malmo",
      "Europe/Oslo" to "Bergen|Trondheim",
      "Europe/Copenhagen" to "Aarhus",
      "Europe/Helsinki" to "Tampere|Turku",
      "Europe/Athens" to "Thessaloniki",
      "Europe/Bucharest" to "Cluj-Napoca",
      "Europe/Prague" to "Brno",
      "Europe/Moscow" to "Saint Petersburg|Kazan",
      "Europe/Istanbul" to "Ankara|Izmir|Antalya",
      "Africa/Johannesburg" to "Cape Town|Durban|Pretoria",
      "Africa/Cairo" to "Alexandria",
      "Africa/Casablanca" to "Marrakesh|Rabat|Fez",
      "Africa/Lagos" to "Abuja",
      "Africa/Nairobi" to "Mombasa",
      "Asia/Dubai" to "Abu Dhabi|Sharjah",
      "Asia/Riyadh" to "Jeddah|Mecca|Medina",
      "Asia/Jerusalem" to "Tel Aviv|Haifa",
      "Asia/Kolkata" to "Mumbai|Delhi|New Delhi|Bengaluru|Bangalore|Chennai|Hyderabad|Pune|Ahmedabad|Jaipur|Kochi|Goa|" +
          "Lucknow|Surat|Indore|Chandigarh",
      "Asia/Karachi" to "Lahore|Islamabad|Rawalpindi",
      "Asia/Tokyo" to "Osaka|Kyoto|Yokohama|Nagoya|Sapporo|Fukuoka|Kobe|Hiroshima",
      "Asia/Seoul" to "Busan|Incheon|Daegu",
      "Asia/Shanghai" to "Beijing|Shenzhen|Guangzhou|Wuhan|Chengdu|Hangzhou|Tianjin|Nanjing|Qingdao|Xi'an",
      "Asia/Taipei" to "Kaohsiung|Taichung",
      "Asia/Ho_Chi_Minh" to "Hanoi|Da Nang",
      "Asia/Bangkok" to "Chiang Mai|Phuket|Pattaya",
      "Asia/Manila" to "Cebu|Davao|Quezon City",
      "Asia/Jakarta" to "Surabaya|Bandung",
      "Asia/Makassar" to "Bali|Denpasar",
      "Asia/Kuala_Lumpur" to "Penang|Johor Bahru",
      "Australia/Sydney" to "Canberra|Wollongong|Newcastle NSW",
      "Australia/Brisbane" to "Gold Coast|Cairns",
      "Australia/Melbourne" to "Geelong",
      "Pacific/Auckland" to "Wellington|Christchurch|Dunedin|Queenstown",
  ).mapValues { (_, cities) -> cities.split('|') }

  /** What people call a country when its official name is something else (ISO code → search words). */
  val countryNicknames: Map<String, String> = mapOf(
      "US" to "USA America", "GB" to "UK Great Britain England Scotland Wales Northern Ireland", "AE" to "UAE",
      "NL" to "Holland", "CZ" to "Czech Republic", "TR" to "Turkey", "CI" to "Ivory Coast", "MM" to "Burma")

  /** Zones renamed since these Portals' tz data was made: newer id → the id older data has. */
  val olderIds: Map<String, String> = mapOf("Europe/Kyiv" to "Europe/Kiev", "America/Nuuk" to "America/Godthab",
      "Asia/Yangon" to "Asia/Rangoon", "Asia/Kolkata" to "Asia/Calcutta", "Asia/Kathmandu" to "Asia/Katmandu",
      "Asia/Ho_Chi_Minh" to "Asia/Saigon", "Pacific/Kanton" to "Pacific/Enderbury", "Atlantic/Faroe" to "Atlantic/Faeroe")
}
