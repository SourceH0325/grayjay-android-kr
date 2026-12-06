package com.futo.platformplayer.dialogs

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.widget.Button
import android.widget.EditText
import com.futo.platformplayer.R
import com.futo.platformplayer.UIDialogs
import com.futo.platformplayer.activities.MainActivity
import com.futo.platformplayer.fragment.mainactivity.main.SourcesFragment
import com.futo.platformplayer.readBytes
import com.futo.platformplayer.states.StateApp
import com.futo.platformplayer.states.StateBackup
import com.futo.platformplayer.views.buttons.BigButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ImportOptionsDialog: AlertDialog {
    private val _context: MainActivity;

    private lateinit var _button_import_zip: BigButton;
    private lateinit var _button_import_ezip: BigButton;
    private lateinit var _button_import_txt: BigButton;
    private lateinit var _button_import_newpipe_subs: BigButton;
    private lateinit var _button_import_platform: BigButton;
    private lateinit var _button_close: Button;


    constructor(context: MainActivity): super(context) {
        _context = context;
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState);
        setContentView(LayoutInflater.from(context).inflate(R.layout.dialog_import_options, null));
        _button_import_zip = findViewById(R.id.button_import_zip);
        _button_import_ezip = findViewById(R.id.button_import_ezip);
        _button_import_txt = findViewById(R.id.button_import_txt);
        _button_import_newpipe_subs = findViewById(R.id.button_import_newpipe_subs);
        _button_import_platform = findViewById(R.id.button_import_platform);
        _button_close = findViewById(R.id.button_cancel);

        _button_import_zip.onClick.subscribe {
            dismiss();
            StateApp.instance.requestFileReadAccess(_context, null, "application/zip") {
                StateApp.instance.scopeOrNull?.launch(Dispatchers.IO) {
                    val file = it ?: return@launch;
                    try {
                        val input = context.contentResolver.openInputStream(file.uri) ?: throw IllegalStateException("Unable to open ${file.uri}");
                        val import = input.use { stream -> StateBackup.readZip(stream) };
                        withContext(Dispatchers.Main) {
                            StateBackup.import(_context, StateApp.instance.scope, import);
                        }
                    }
                    catch(ex: Throwable) {
                        withContext(Dispatchers.Main) {
                            UIDialogs.toast(context.getString(R.string.failed_to_import_invalid_format, ex.message ?: ""));
                        }
                    }
                }
            };
        }
        _button_import_ezip.onClick.subscribe {
            dismiss();
            StateApp.instance.requestFileReadAccess(_context, null, "*/*") {
                StateApp.instance.scopeOrNull?.launch(Dispatchers.IO) {
                    val zipBytes = it?.readBytes(context) ?: return@launch;
                    withContext(Dispatchers.Main) {
                        if (StateBackup.requiresPasswordForBytes(zipBytes))
                            promptPasswordAndImport(zipBytes);
                        else
                            importEzip(zipBytes, "");
                    }
                }
            };
        }
        _button_import_txt.onClick.subscribe  {
            dismiss();
            StateApp.instance.requestFileReadAccess(_context, null, "text/plain") {
                StateApp.instance.scopeOrNull?.launch(Dispatchers.IO) {
                    val txtBytes = it?.readBytes(context) ?: return@launch;
                    val txt = String(txtBytes);
                    withContext(Dispatchers.Main) {
                        try {
                            StateBackup.importTxt(_context, txt);
                        }
                        catch(ex: Throwable) {
                            UIDialogs.toast(context.getString(R.string.failed_to_import_invalid_format, ex.message ?: ""));
                        }
                    }
                }
            };
        }
        _button_import_newpipe_subs.onClick.subscribe  {
            dismiss();
            StateApp.instance.requestFileReadAccess(_context, null, "application/json") {
                StateApp.instance.scopeOrNull?.launch(Dispatchers.IO) {
                    val jsonBytes = it?.readBytes(context) ?: return@launch;
                    val json = String(jsonBytes);
                    withContext(Dispatchers.Main) {
                        try {
                            StateBackup.importNewPipeSubs(_context, json);
                        }
                        catch(ex: Throwable) {
                            UIDialogs.toast(context.getString(R.string.failed_to_import_invalid_format, ex.message ?: ""));
                        }
                    }
                }
            };
        };
        _button_import_platform.onClick.subscribe  {
            dismiss();
            _context.navigate(_context.getFragment<SourcesFragment>());
        };
        _button_close.setOnClickListener {
            dismiss();
        }
    }

    private fun promptPasswordAndImport(zipBytes: ByteArray) {
        val input = EditText(_context);
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD;
        input.hint = context.getString(R.string.password_hint);

        AlertDialog.Builder(_context)
            .setTitle(context.getString(R.string.backup_password_title))
            .setMessage(context.getString(R.string.backup_password_message))
            .setView(input)
            .setPositiveButton(context.getString(R.string.restore)) { _, _ ->
                importEzip(zipBytes, input.text?.toString() ?: "");
            }
            .setNegativeButton(context.getString(R.string.cancel), null)
            .show();
    }

    private fun importEzip(zipBytes: ByteArray, password: String) {
        StateApp.instance.scopeOrNull?.launch(Dispatchers.IO) {
            try {
                StateBackup.importEncryptedZipBytes(_context, StateApp.instance.scope, zipBytes, password);
            }
            catch(ex: Throwable) {
                withContext(Dispatchers.Main) {
                    UIDialogs.toast(context.getString(R.string.failed_to_import_wrong_password, ex.message ?: ""));
                }
            }
        }
    }

    override fun dismiss() {
        super.dismiss();
    }

}