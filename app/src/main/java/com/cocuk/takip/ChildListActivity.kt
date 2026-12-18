package com.cocuk.takip

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class ChildListActivity : AppCompatActivity() {

    private lateinit var dbHelper: DatabaseHelper
    private lateinit var lvChildren: ListView
    private lateinit var tvEmptyInfo: TextView
    private lateinit var btnAddChild: Button
    private var childList: List<Child> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_child_list)

        dbHelper = DatabaseHelper(this)
        lvChildren = findViewById(R.id.lvChildren)
        tvEmptyInfo = findViewById(R.id.tvEmptyInfo)
        btnAddChild = findViewById(R.id.btnAddChild)

        loadChildren()

        btnAddChild.setOnClickListener {
            showAddChildDialog()
        }

        lvChildren.setOnItemClickListener { _, _, position, _ ->
            val selectedChild = childList[position]
            openMainActivity(selectedChild)
        }

        // İlk girişte hiç kayıt yoksa otomatik kayıt penceresini aç
        if (childList.isEmpty()) {
            showAddChildDialog()
        }
    }

    override fun onResume() {
        super.onResume()
        loadChildren()
    }

    private fun loadChildren() {
        childList = dbHelper.getAllChildren()
        if (childList.isEmpty()) {
            tvEmptyInfo.text = "Henüz kayıtlı çocuk yok. Yeni kayıt oluşturmak için aşağıdaki butona basın."
        } else {
            tvEmptyInfo.text = "Takip etmek için listeden bir çocuk seçin veya yeni kayıt oluşturun."
        }
        val names = childList.map { "${it.name} ${it.surname} (${it.birthdate})" }
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
        lvChildren.adapter = adapter
    }

    private fun showAddChildDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 10)
        }

        val etName = EditText(this).apply {
            hint = "Adı"
        }
        val etSurname = EditText(this).apply {
            hint = "Soyadı"
        }
        val etBirthdate = EditText(this).apply {
            hint = "Doğum Tarihi (GG.AA.YYYY)"
        }

        layout.addView(etName)
        layout.addView(etSurname)
        layout.addView(etBirthdate)

        AlertDialog.Builder(this)
            .setTitle("Yeni Çocuk Kaydı")
            .setView(layout)
            .setPositiveButton("Kaydet") { _, _ ->
                val name = etName.text.toString().trim()
                val surname = etSurname.text.toString().trim()
                val birthdate = etBirthdate.text.toString().trim()

                if (name.isEmpty() || surname.isEmpty() || birthdate.isEmpty()) {
                    Toast.makeText(this, "Lütfen tüm alanları doldurun.", Toast.LENGTH_SHORT).show()
                } else {
                    val newId = dbHelper.addChild(name, surname, birthdate)
                    loadChildren()
                    openMainActivity(Child(newId, name, surname, birthdate))
                }
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun openMainActivity(child: Child) {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra("CHILD_ID", child.id)
            putExtra("CHILD_NAME", "${child.name} ${child.surname}")
            putExtra("CHILD_BIRTHDATE", child.birthdate)
        }
        startActivity(intent)
    }
}
