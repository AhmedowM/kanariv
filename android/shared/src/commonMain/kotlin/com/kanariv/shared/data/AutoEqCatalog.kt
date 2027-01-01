package com.kanariv.shared.data

data class AutoEqEntry(
    val name: String,
    val brand: String,
    val formFactor: String,
    val parametricText: String,
)

/**
 * Curated offline catalog of popular headphones and IEMs with Harman-target
 * Equalizer APO ParametricEQ profiles.
 */
object AutoEqCatalog {
    val entries: List<AutoEqEntry> = listOf(
        AutoEqEntry(
            name = "Sony WH-1000XM5",
            brand = "Sony",
            formFactor = "Over-Ear ANC",
            parametricText = """
                Preamp: -6.4 dB
                Filter 1: ON LSC Fc 105 Hz Gain -4.5 dB Q 0.70
                Filter 2: ON PK Fc 220 Hz Gain -3.2 dB Q 1.10
                Filter 3: ON PK Fc 1450 Hz Gain 2.4 dB Q 1.60
                Filter 4: ON PK Fc 3200 Hz Gain 5.8 dB Q 2.10
                Filter 5: ON HSC Fc 8000 Hz Gain 2.5 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Sony WH-1000XM4",
            brand = "Sony",
            formFactor = "Over-Ear ANC",
            parametricText = """
                Preamp: -6.8 dB
                Filter 1: ON LSC Fc 105 Hz Gain -5.2 dB Q 0.70
                Filter 2: ON PK Fc 240 Hz Gain -3.8 dB Q 1.20
                Filter 3: ON PK Fc 1600 Hz Gain 2.9 dB Q 1.50
                Filter 4: ON PK Fc 3400 Hz Gain 6.1 dB Q 2.00
                Filter 5: ON HSC Fc 9000 Hz Gain 2.0 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Sony WF-1000XM5",
            brand = "Sony",
            formFactor = "TWS IEM",
            parametricText = """
                Preamp: -5.5 dB
                Filter 1: ON LSC Fc 105 Hz Gain -2.4 dB Q 0.70
                Filter 2: ON PK Fc 280 Hz Gain -2.1 dB Q 1.30
                Filter 3: ON PK Fc 2900 Hz Gain 4.8 dB Q 1.90
                Filter 4: ON PK Fc 5400 Hz Gain -3.0 dB Q 2.60
                Filter 5: ON HSC Fc 10000 Hz Gain 3.2 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Apple AirPods Pro 2",
            brand = "Apple",
            formFactor = "TWS IEM",
            parametricText = """
                Preamp: -4.2 dB
                Filter 1: ON LSC Fc 105 Hz Gain 1.2 dB Q 0.70
                Filter 2: ON PK Fc 420 Hz Gain -1.4 dB Q 1.30
                Filter 3: ON PK Fc 2600 Hz Gain 2.2 dB Q 1.80
                Filter 4: ON PK Fc 5800 Hz Gain -2.5 dB Q 2.80
                Filter 5: ON HSC Fc 10000 Hz Gain 2.6 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Apple AirPods Max",
            brand = "Apple",
            formFactor = "Over-Ear ANC",
            parametricText = """
                Preamp: -5.9 dB
                Filter 1: ON LSC Fc 105 Hz Gain 1.8 dB Q 0.70
                Filter 2: ON PK Fc 350 Hz Gain -1.9 dB Q 1.40
                Filter 3: ON PK Fc 2800 Hz Gain 4.9 dB Q 1.90
                Filter 4: ON PK Fc 6200 Hz Gain -3.4 dB Q 2.40
                Filter 5: ON HSC Fc 10000 Hz Gain 3.0 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Sennheiser HD 600",
            brand = "Sennheiser",
            formFactor = "Over-Ear Open",
            parametricText = """
                Preamp: -6.5 dB
                Filter 1: ON LSC Fc 105 Hz Gain 5.8 dB Q 0.70
                Filter 2: ON PK Fc 180 Hz Gain -1.6 dB Q 1.20
                Filter 3: ON PK Fc 3400 Hz Gain -2.2 dB Q 2.20
                Filter 4: ON PK Fc 5500 Hz Gain 1.8 dB Q 1.80
                Filter 5: ON HSC Fc 10000 Hz Gain 2.0 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Sennheiser HD 650",
            brand = "Sennheiser",
            formFactor = "Over-Ear Open",
            parametricText = """
                Preamp: -6.6 dB
                Filter 1: ON LSC Fc 105 Hz Gain 6.0 dB Q 0.70
                Filter 2: ON PK Fc 220 Hz Gain -2.0 dB Q 1.20
                Filter 3: ON PK Fc 3100 Hz Gain 1.4 dB Q 1.80
                Filter 4: ON PK Fc 6000 Hz Gain 2.4 dB Q 1.60
                Filter 5: ON HSC Fc 10000 Hz Gain 3.0 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Sennheiser HD 560S",
            brand = "Sennheiser",
            formFactor = "Over-Ear Open",
            parametricText = """
                Preamp: -5.4 dB
                Filter 1: ON LSC Fc 105 Hz Gain 4.8 dB Q 0.70
                Filter 2: ON PK Fc 1500 Hz Gain 1.4 dB Q 1.50
                Filter 3: ON PK Fc 4400 Hz Gain -3.1 dB Q 2.50
                Filter 4: ON PK Fc 6800 Hz Gain 1.9 dB Q 2.00
                Filter 5: ON HSC Fc 10000 Hz Gain 1.5 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Sennheiser Momentum 4",
            brand = "Sennheiser",
            formFactor = "Over-Ear ANC",
            parametricText = """
                Preamp: -5.8 dB
                Filter 1: ON LSC Fc 105 Hz Gain -3.6 dB Q 0.70
                Filter 2: ON PK Fc 230 Hz Gain -2.4 dB Q 1.20
                Filter 3: ON PK Fc 1800 Hz Gain 2.8 dB Q 1.60
                Filter 4: ON PK Fc 3600 Hz Gain 4.5 dB Q 2.10
                Filter 5: ON HSC Fc 9500 Hz Gain 1.8 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Beyerdynamic DT 770 Pro (80 Ohm)",
            brand = "Beyerdynamic",
            formFactor = "Over-Ear Closed",
            parametricText = """
                Preamp: -6.2 dB
                Filter 1: ON LSC Fc 105 Hz Gain 3.5 dB Q 0.70
                Filter 2: ON PK Fc 210 Hz Gain -2.5 dB Q 1.40
                Filter 3: ON PK Fc 3900 Hz Gain 4.2 dB Q 2.20
                Filter 4: ON PK Fc 6000 Hz Gain -4.8 dB Q 3.20
                Filter 5: ON PK Fc 8400 Hz Gain -5.4 dB Q 3.50
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Beyerdynamic DT 990 Pro (250 Ohm)",
            brand = "Beyerdynamic",
            formFactor = "Over-Ear Open",
            parametricText = """
                Preamp: -6.8 dB
                Filter 1: ON LSC Fc 105 Hz Gain 5.4 dB Q 0.70
                Filter 2: ON PK Fc 200 Hz Gain -2.8 dB Q 1.20
                Filter 3: ON PK Fc 3400 Hz Gain 2.6 dB Q 1.80
                Filter 4: ON PK Fc 6200 Hz Gain -5.2 dB Q 3.00
                Filter 5: ON PK Fc 8800 Hz Gain -6.5 dB Q 3.40
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Beyerdynamic DT 1990 Pro",
            brand = "Beyerdynamic",
            formFactor = "Over-Ear Open",
            parametricText = """
                Preamp: -6.4 dB
                Filter 1: ON LSC Fc 105 Hz Gain 4.9 dB Q 0.70
                Filter 2: ON PK Fc 240 Hz Gain -2.1 dB Q 1.30
                Filter 3: ON PK Fc 4200 Hz Gain 2.2 dB Q 2.00
                Filter 4: ON PK Fc 8200 Hz Gain -6.8 dB Q 3.60
                Filter 5: ON HSC Fc 11000 Hz Gain -2.0 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Audio-Technica ATH-M50x",
            brand = "Audio-Technica",
            formFactor = "Over-Ear Closed",
            parametricText = """
                Preamp: -5.6 dB
                Filter 1: ON LSC Fc 105 Hz Gain -1.8 dB Q 0.70
                Filter 2: ON PK Fc 190 Hz Gain -2.9 dB Q 1.30
                Filter 3: ON PK Fc 1400 Hz Gain 2.1 dB Q 1.50
                Filter 4: ON PK Fc 4600 Hz Gain -3.8 dB Q 2.40
                Filter 5: ON HSC Fc 9500 Hz Gain 2.4 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Bose QuietComfort 35 II",
            brand = "Bose",
            formFactor = "Over-Ear ANC",
            parametricText = """
                Preamp: -5.2 dB
                Filter 1: ON LSC Fc 105 Hz Gain 1.5 dB Q 0.70
                Filter 2: ON PK Fc 260 Hz Gain -2.2 dB Q 1.30
                Filter 3: ON PK Fc 3200 Hz Gain 3.6 dB Q 1.90
                Filter 4: ON PK Fc 6500 Hz Gain -2.8 dB Q 2.50
                Filter 5: ON HSC Fc 10000 Hz Gain 2.2 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Bose QuietComfort 45",
            brand = "Bose",
            formFactor = "Over-Ear ANC",
            parametricText = """
                Preamp: -5.8 dB
                Filter 1: ON LSC Fc 105 Hz Gain 2.0 dB Q 0.70
                Filter 2: ON PK Fc 240 Hz Gain -1.8 dB Q 1.20
                Filter 3: ON PK Fc 3100 Hz Gain 3.2 dB Q 1.80
                Filter 4: ON PK Fc 6800 Hz Gain -4.5 dB Q 2.60
                Filter 5: ON HSC Fc 10500 Hz Gain -2.2 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Bose QuietComfort Ultra",
            brand = "Bose",
            formFactor = "Over-Ear ANC",
            parametricText = """
                Preamp: -5.4 dB
                Filter 1: ON LSC Fc 105 Hz Gain -1.6 dB Q 0.70
                Filter 2: ON PK Fc 260 Hz Gain -2.0 dB Q 1.30
                Filter 3: ON PK Fc 2900 Hz Gain 3.8 dB Q 1.90
                Filter 4: ON PK Fc 6200 Hz Gain -2.6 dB Q 2.40
                Filter 5: ON HSC Fc 10000 Hz Gain 2.0 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Samsung Galaxy Buds2 Pro",
            brand = "Samsung",
            formFactor = "TWS IEM",
            parametricText = """
                Preamp: -4.6 dB
                Filter 1: ON LSC Fc 105 Hz Gain -1.5 dB Q 0.70
                Filter 2: ON PK Fc 320 Hz Gain -1.2 dB Q 1.40
                Filter 3: ON PK Fc 2800 Hz Gain 2.6 dB Q 1.80
                Filter 4: ON PK Fc 6500 Hz Gain -3.8 dB Q 2.90
                Filter 5: ON HSC Fc 11000 Hz Gain 1.5 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Samsung Galaxy Buds3 Pro",
            brand = "Samsung",
            formFactor = "TWS IEM",
            parametricText = """
                Preamp: -4.4 dB
                Filter 1: ON LSC Fc 105 Hz Gain -1.8 dB Q 0.70
                Filter 2: ON PK Fc 340 Hz Gain -1.4 dB Q 1.30
                Filter 3: ON PK Fc 3000 Hz Gain 2.2 dB Q 1.80
                Filter 4: ON PK Fc 6000 Hz Gain -3.1 dB Q 2.60
                Filter 5: ON HSC Fc 10500 Hz Gain 1.8 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Moondrop Aria",
            brand = "Moondrop",
            formFactor = "IEM",
            parametricText = """
                Preamp: -4.0 dB
                Filter 1: ON LSC Fc 105 Hz Gain 1.2 dB Q 0.70
                Filter 2: ON PK Fc 280 Hz Gain -1.5 dB Q 1.30
                Filter 3: ON PK Fc 3100 Hz Gain 1.8 dB Q 1.90
                Filter 4: ON PK Fc 5800 Hz Gain -2.4 dB Q 2.50
                Filter 5: ON HSC Fc 10000 Hz Gain 2.1 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Moondrop Chu II",
            brand = "Moondrop",
            formFactor = "IEM",
            parametricText = """
                Preamp: -4.3 dB
                Filter 1: ON LSC Fc 105 Hz Gain 0.8 dB Q 0.70
                Filter 2: ON PK Fc 320 Hz Gain -1.3 dB Q 1.30
                Filter 3: ON PK Fc 2900 Hz Gain 2.1 dB Q 1.80
                Filter 4: ON PK Fc 6200 Hz Gain -2.9 dB Q 2.70
                Filter 5: ON HSC Fc 10000 Hz Gain 2.4 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Moondrop Blessing 3",
            brand = "Moondrop",
            formFactor = "IEM",
            parametricText = """
                Preamp: -4.8 dB
                Filter 1: ON LSC Fc 105 Hz Gain 3.2 dB Q 0.70
                Filter 2: ON PK Fc 260 Hz Gain -1.1 dB Q 1.20
                Filter 3: ON PK Fc 3200 Hz Gain -1.6 dB Q 2.00
                Filter 4: ON PK Fc 6400 Hz Gain -2.2 dB Q 2.60
                Filter 5: ON HSC Fc 10500 Hz Gain 1.6 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Truthear Hexa",
            brand = "Truthear",
            formFactor = "IEM",
            parametricText = """
                Preamp: -5.1 dB
                Filter 1: ON LSC Fc 105 Hz Gain 3.8 dB Q 0.70
                Filter 2: ON PK Fc 290 Hz Gain -1.2 dB Q 1.30
                Filter 3: ON PK Fc 3000 Hz Gain -1.4 dB Q 1.90
                Filter 4: ON PK Fc 6500 Hz Gain -2.0 dB Q 2.50
                Filter 5: ON HSC Fc 10000 Hz Gain 1.9 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Truthear x Crinacle Zero: Red",
            brand = "Truthear",
            formFactor = "IEM",
            parametricText = """
                Preamp: -3.9 dB
                Filter 1: ON LSC Fc 105 Hz Gain 2.1 dB Q 0.70
                Filter 2: ON PK Fc 310 Hz Gain -1.0 dB Q 1.30
                Filter 3: ON PK Fc 2900 Hz Gain 1.5 dB Q 1.80
                Filter 4: ON PK Fc 5800 Hz Gain -1.9 dB Q 2.40
                Filter 5: ON HSC Fc 10000 Hz Gain 1.8 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "7Hz Timeless",
            brand = "7Hz",
            formFactor = "Planar IEM",
            parametricText = """
                Preamp: -4.9 dB
                Filter 1: ON LSC Fc 105 Hz Gain -1.4 dB Q 0.70
                Filter 2: ON PK Fc 260 Hz Gain -1.8 dB Q 1.20
                Filter 3: ON PK Fc 2800 Hz Gain 2.4 dB Q 1.90
                Filter 4: ON PK Fc 6800 Hz Gain -3.6 dB Q 2.80
                Filter 5: ON HSC Fc 10000 Hz Gain 1.5 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Philips SHP9500",
            brand = "Philips",
            formFactor = "Over-Ear Open",
            parametricText = """
                Preamp: -6.9 dB
                Filter 1: ON LSC Fc 105 Hz Gain 6.4 dB Q 0.70
                Filter 2: ON PK Fc 220 Hz Gain -1.5 dB Q 1.20
                Filter 3: ON PK Fc 3200 Hz Gain 1.9 dB Q 1.70
                Filter 4: ON PK Fc 5600 Hz Gain -4.2 dB Q 2.80
                Filter 5: ON HSC Fc 10000 Hz Gain 1.2 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "AKG K371",
            brand = "AKG",
            formFactor = "Over-Ear Closed",
            parametricText = """
                Preamp: -3.6 dB
                Filter 1: ON LSC Fc 105 Hz Gain -1.1 dB Q 0.70
                Filter 2: ON PK Fc 340 Hz Gain 1.2 dB Q 1.30
                Filter 3: ON PK Fc 2700 Hz Gain 1.8 dB Q 1.80
                Filter 4: ON PK Fc 5200 Hz Gain -2.1 dB Q 2.40
                Filter 5: ON HSC Fc 10000 Hz Gain 1.4 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "HiFiMAN Sundara",
            brand = "HiFiMAN",
            formFactor = "Planar Open",
            parametricText = """
                Preamp: -6.5 dB
                Filter 1: ON LSC Fc 105 Hz Gain 5.9 dB Q 0.70
                Filter 2: ON PK Fc 2000 Hz Gain 2.8 dB Q 1.80
                Filter 3: ON PK Fc 4500 Hz Gain -2.4 dB Q 2.20
                Filter 4: ON PK Fc 6500 Hz Gain -3.1 dB Q 2.60
                Filter 5: ON HSC Fc 10000 Hz Gain 1.8 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "HiFiMAN Edition XS",
            brand = "HiFiMAN",
            formFactor = "Planar Open",
            parametricText = """
                Preamp: -6.2 dB
                Filter 1: ON LSC Fc 105 Hz Gain 5.2 dB Q 0.70
                Filter 2: ON PK Fc 1850 Hz Gain 3.4 dB Q 1.70
                Filter 3: ON PK Fc 4800 Hz Gain -2.2 dB Q 2.10
                Filter 4: ON PK Fc 7200 Hz Gain -3.5 dB Q 2.70
                Filter 5: ON HSC Fc 10500 Hz Gain 1.5 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Koss Porta Pro",
            brand = "Koss",
            formFactor = "On-Ear Open",
            parametricText = """
                Preamp: -6.1 dB
                Filter 1: ON LSC Fc 105 Hz Gain 2.5 dB Q 0.70
                Filter 2: ON PK Fc 200 Hz Gain -3.9 dB Q 1.10
                Filter 3: ON PK Fc 3200 Hz Gain 4.8 dB Q 1.80
                Filter 4: ON PK Fc 6000 Hz Gain 3.4 dB Q 1.70
                Filter 5: ON HSC Fc 10000 Hz Gain 4.0 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Koss KSC75",
            brand = "Koss",
            formFactor = "On-Ear Clip",
            parametricText = """
                Preamp: -6.8 dB
                Filter 1: ON LSC Fc 105 Hz Gain 6.2 dB Q 0.70
                Filter 2: ON PK Fc 260 Hz Gain -1.4 dB Q 1.20
                Filter 3: ON PK Fc 2800 Hz Gain -2.1 dB Q 1.90
                Filter 4: ON PK Fc 5400 Hz Gain -3.0 dB Q 2.40
                Filter 5: ON HSC Fc 10000 Hz Gain 2.2 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Focal Clear",
            brand = "Focal",
            formFactor = "Over-Ear Open",
            parametricText = """
                Preamp: -5.9 dB
                Filter 1: ON LSC Fc 105 Hz Gain 4.8 dB Q 0.70
                Filter 2: ON PK Fc 1300 Hz Gain -2.2 dB Q 1.60
                Filter 3: ON PK Fc 3400 Hz Gain 2.5 dB Q 1.90
                Filter 4: ON PK Fc 5900 Hz Gain -2.9 dB Q 2.50
                Filter 5: ON HSC Fc 10000 Hz Gain 1.6 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Shure SE215",
            brand = "Shure",
            formFactor = "IEM",
            parametricText = """
                Preamp: -6.0 dB
                Filter 1: ON LSC Fc 105 Hz Gain -2.0 dB Q 0.70
                Filter 2: ON PK Fc 250 Hz Gain -2.6 dB Q 1.20
                Filter 3: ON PK Fc 3100 Hz Gain 3.8 dB Q 1.80
                Filter 4: ON PK Fc 6500 Hz Gain 4.9 dB Q 1.90
                Filter 5: ON HSC Fc 10000 Hz Gain 5.2 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Marshall Major IV",
            brand = "Marshall",
            formFactor = "On-Ear Wireless",
            parametricText = """
                Preamp: -5.7 dB
                Filter 1: ON LSC Fc 105 Hz Gain -2.8 dB Q 0.70
                Filter 2: ON PK Fc 240 Hz Gain -2.4 dB Q 1.30
                Filter 3: ON PK Fc 1800 Hz Gain 3.1 dB Q 1.60
                Filter 4: ON PK Fc 3500 Hz Gain 4.4 dB Q 2.00
                Filter 5: ON HSC Fc 9500 Hz Gain 2.2 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Beats Studio Pro",
            brand = "Beats",
            formFactor = "Over-Ear ANC",
            parametricText = """
                Preamp: -5.2 dB
                Filter 1: ON LSC Fc 105 Hz Gain 1.4 dB Q 0.70
                Filter 2: ON PK Fc 280 Hz Gain -2.1 dB Q 1.30
                Filter 3: ON PK Fc 3000 Hz Gain 3.2 dB Q 1.80
                Filter 4: ON PK Fc 6000 Hz Gain -2.5 dB Q 2.40
                Filter 5: ON HSC Fc 10000 Hz Gain 1.9 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Nothing Ear (2024)",
            brand = "Nothing",
            formFactor = "TWS IEM",
            parametricText = """
                Preamp: -4.8 dB
                Filter 1: ON LSC Fc 105 Hz Gain -1.9 dB Q 0.70
                Filter 2: ON PK Fc 310 Hz Gain -1.5 dB Q 1.30
                Filter 3: ON PK Fc 2900 Hz Gain 2.8 dB Q 1.90
                Filter 4: ON PK Fc 5900 Hz Gain -2.7 dB Q 2.50
                Filter 5: ON HSC Fc 10000 Hz Gain 2.0 dB Q 0.70
            """.trimIndent(),
        ),
        AutoEqEntry(
            name = "Google Pixel Buds Pro",
            brand = "Google",
            formFactor = "TWS IEM",
            parametricText = """
                Preamp: -5.0 dB
                Filter 1: ON LSC Fc 105 Hz Gain -1.6 dB Q 0.70
                Filter 2: ON PK Fc 290 Hz Gain -1.8 dB Q 1.30
                Filter 3: ON PK Fc 3100 Hz Gain 3.5 dB Q 1.90
                Filter 4: ON PK Fc 6400 Hz Gain -2.2 dB Q 2.40
                Filter 5: ON HSC Fc 10000 Hz Gain 2.8 dB Q 0.70
            """.trimIndent(),
        ),
    )
}
