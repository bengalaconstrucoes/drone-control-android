package com.hy.dronecontrol

import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private val link = DroneLink()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tv = TextView(this)
        tv.text = "DroneControl"
        val btnConnect = Button(this)
        btnConnect.text = "Conectar"
        btnConnect.setOnClickListener { link.open() }
        val btnPhoto = Button(this)
        btnPhoto.text = "Foto"
        btnPhoto.setOnClickListener { link.sendPhoto() }
        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        layout.addView(tv)
        layout.addView(btnConnect)
        layout.addView(btnPhoto)
        setContentView(layout)
    }
}
