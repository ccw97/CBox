package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.content.pm.PackageManager;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;

import org.jetbrains.annotations.NotNull;

public class AboutDialog extends BaseDialog {

    public AboutDialog(@NonNull @NotNull Context context) {
        super(context);
        setContentView(R.layout.dialog_about);
        TextView version = findViewById(R.id.aboutVersion);
        try {
            String name = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            version.setText(context.getString(R.string.about_version, name));
        } catch (PackageManager.NameNotFoundException unavailable) {
            version.setText(context.getString(R.string.about_version, "—"));
        }
    }
}
