package com.simohypers.limusic.data.backup

/**
 * Room's identity hash for each `MusicDatabase` version, from `core/data/schemas/com.simohypers.limusic.data.db.MusicDatabase/<v>.json`
 * (`database.identityHash`). A restore refuses a database whose `room_master_table` hash isn't the one for its version
 * (a fork with other tables at the same number). `RoomIdentityHashesTest` keeps this in step with the schema files:
 * add a line when the database version goes up.
 */
internal val ROOM_IDENTITY_HASHES: Map<Int, String> =
    mapOf(
        1 to "584c84929cc872dea0e4fa287c3c6809",
        2 to "14d2c65b6b4198551803f29f8a2e910b",
        3 to "4b35660db52d28273c9895154a12f612",
        4 to "b1e1a0777472547d57ea94b48a2389cc",
        5 to "1e7b27d2878c77efb1bd23ba83b19ed7",
        6 to "8f0e25f7ac79603e6ad88361c05971c1",
        7 to "c7c9f2de0f2ab0902903f4c0a7eecd8e",
        8 to "5fecbabca296ac72dfee61d52e58ec1e",
        9 to "7aeb51e95a61c88942636866ce779d9a",
        10 to "a34c5cbf507b812a58ee694e6849042c",
        11 to "fd5a298eb3e278b2613e40ea10bc0ab6",
        12 to "1dc931637b20d7a98c65235800cbb46b",
        13 to "1dc931637b20d7a98c65235800cbb46b",
        14 to "a91b7b4124e9a43e83b5c46bfa9349ea",
        15 to "28afc5cd15e62cdb005edf19fb13de8c",
        16 to "7c784f99ced490217cd281c7ce9b44ed",
        17 to "1ab1e224c6ef99475bd9777e61136dad",
        18 to "ba9bf4dc639cf820b208ba5a778e7a2a",
        19 to "e8ebc54ed7390e85521d6febe86ca69e",
        20 to "faf5ec79cf1adb54bdfb676ff9d0cca6",
        21 to "69e8165d21a7cebb61fad6f6aaaf96ba",
        22 to "badf4db8a0a5b5c71c298c737721b39b",
        23 to "b9133b5fe846218424a55b2baba133bc",
        24 to "24e2fa4fbb1e0617287ff4e40986d1dc",
        25 to "0b9645c041c87c1546828c4a993c10ad",
        26 to "2cff788a3a2999f803e8333336cb4fe1",
        27 to "8f954aee68daab15d3861dda14e089f3",
        28 to "d972ac226e6f52c47fe2abbc0896a5d6",
        29 to "feaabb0e5784b5d218f14b9e2f9d2dcc",
        30 to "de519f8ca5d90629822e3d58d59cb4f8",
        31 to "faae9b4e0e33e829ac555d879b19c458",
        32 to "d3f4b4027447718e8d1ee3bccece7713",
        33 to "59d8ba15298600371b132315fa4044b4",
        34 to "59d8ba15298600371b132315fa4044b4",
    )
