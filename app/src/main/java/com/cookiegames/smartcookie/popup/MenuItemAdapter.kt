/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * Created by CookieJarApps 7/11/2020 */

package com.cookiegames.smartcookie.popup

import android.content.Context
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.cookiegames.smartcookie.R
import com.cookiegames.smartcookie.browser.MenuDividerClass
import com.cookiegames.smartcookie.browser.MenuItemClass
import com.cookiegames.smartcookie.preference.UserPreferences
import javax.inject.Inject

class MenuItemAdapter(
        private val mContext: Context,
        private val items: MutableList<out Any>,
        private val dark: Boolean = false
) : BaseAdapter() {

    @Inject
    lateinit var userPreferences: UserPreferences

    override fun getCount(): Int {
        // TODO Auto-generated method stub
        return items.size
    }

    override fun getItemId(position: Int): Long {
        // TODO Auto-generated method stub
        return position.toLong()
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View? {
        val inflater = mContext.getSystemService(Context.LAYOUT_INFLATER_SERVICE) as LayoutInflater

        // TODO: Move to an item decoration for dividers
        when(items[position]){
            is MenuItemClass ->{
                val row: View = inflater.inflate(R.layout.menu_row, parent, false)

                val icon: ImageView = row.findViewById<View>(R.id.imgIcon) as ImageView
                val title: TextView = row.findViewById<View>(R.id.txtTitle) as TextView

                // SafeWeb: the icon sits on a circular wash, from the same dark flag as the panel.
                row.findViewById<View>(R.id.iconCircle)?.setBackgroundResource(
                        if (dark) R.drawable.circle_button_dark else R.drawable.circle_button_light)
                icon.setImageResource((items[position] as MenuItemClass).icon)
                title.text = mContext.resources?.getString((items[position] as MenuItemClass).name)

                // SafeWeb: explicit on-surface colour, from the same flag that picks the panel
                // surface. Reading the theme's iconColor and testing it against pure black broke
                // as soon as the theme followed the system, and left white text on a white panel.
                val onSurface = ContextCompat.getColor(mContext, if (dark) R.color.white else R.color.black)
                title.setTextColor(onSurface)
                ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(onSurface))

                return row
            }
            is MenuDividerClass -> {
                val divider = inflater.inflate(R.layout.divider, parent, false)
                // SafeWeb: the upstream divider is 12% black, invisible on the dark panel.
                divider.findViewById<View>(R.id.view)?.setBackgroundColor(
                        if (dark) 0x33FFFFFF.toInt() else 0x1F000000)
                return divider
            }
            else -> return null
        }


    }

    override fun getItem(position: Int): Any {
        return items.get(position)
    }

}