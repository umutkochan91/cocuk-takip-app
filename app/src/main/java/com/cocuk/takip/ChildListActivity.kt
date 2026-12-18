package com.cocuk.takip

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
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
            showAddOrEditChildDialog(null)
        }

        if (childList.isEmpty()) {
            showAddOrEditChildDialog(null)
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
        lvChildren.adapter = ChildAdapter(childList)
    }

    private fun showAddOrEditChildDialog(existingChild: Child?) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 10)
        }

        val etName = EditText(this).apply {
            hint = "Adı"
            setText(existingChild?.name ?: "")
        }
        val etSurname = EditText(this).apply {
            hint = "Soyadı"
            setText(existingChild?.surname ?: "")
        }
        val etBirthdate = EditText(this).apply {
            hint = "Doğum Tarihi (GG.AA.YYYY)"
            setText(existingChild?.birthdate ?: "")
        }

        layout.addView(etName)
        layout.addView(etSurname)
        layout.addView(etBirthdate)

        val isEdit = existingChild != null

        AlertDialog.Builder(this)
            .setTitle(if (isEdit) "Çocuk Bilgilerini Düzenle" else "Yeni Çocuk Kaydı")
            .setView(layout)
            .setPositiveButton(if (isEdit) "Güncelle" else "Kaydet") { _, _ ->
                val name = etName.text.toString().trim()
                val surname = etSurname.text.toString().trim()
                val birthdate = etBirthdate.text.toString().trim()

                if (name.isEmpty() || surname.isEmpty() || birthdate.isEmpty()) {
                    Toast.makeText(this, "Lütfen tüm alanları doldurun.", Toast.LENGTH_SHORT).show()
                } else if (isEdit) {
                    dbHelper.updateChild(existingChild!!.id, name, surname, birthdate)
                    Toast.makeText(this, "Bilgiler güncellendi.", Toast.LENGTH_SHORT).show()
                    loadChildren()
                } else {
                    val newId = dbHelper.addChild(name, surname, birthdate)
                    loadChildren()
                    openMainActivity(Child(newId, name, surname, birthdate))
                }
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun showDeleteConfirmDialog(child: Child) {
        AlertDialog.Builder(this)
            .setTitle("Kaydı Sil")
            .setMessage("${child.name} ${child.surname} adlı çocuğun kaydını ve geçmiş verilerini silmek istediğinize emin misiniz?")
            .setPositiveButton("Evet, Sil") { _, _ ->
                dbHelper.deleteChild(child.id)
                Toast.makeText(this, "Kayıt silindi.", Toast.LENGTH_SHORT).show()
                loadChildren()
            }
            .setNegativeButton("Vazgeç", null)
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

    private inner class ChildAdapter(private val items: List<Child>) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = items[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView ?: LayoutInflater.from(this@ChildListActivity)
                .inflate(R.layout.item_child, parent, false)

            val child = items[position]
            val tvName = view.findViewById<TextView>(R.id.tvChildItemName)
            val btnEdit = view.findViewById<ImageButton>(R.id.btnEditChild)
            val btnDelete = view.findViewById<ImageButton>(R.id.btnDeleteChild)

            tvName.text = "${child.name} ${child.surname} (${child.birthdate})"

            view.setOnClickListener {
                openMainActivity(child)
            }
            btnEdit.setOnClickListener {
                showAddOrEditChildDialog(child)
            }
            btnDelete.setOnClickListener {
                showDeleteConfirmDialog(child)
            }

            return view
        }
    }
}
