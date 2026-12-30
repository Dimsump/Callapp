package com.example.call

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider

class SettingsFragment : Fragment() {

    private lateinit var callModeSpinner: Spinner
    private lateinit var hangupDelayEt: EditText
    private lateinit var recallDelayEt: EditText
    private lateinit var editMaxHangupEt: EditText
    private lateinit var editMaxRecallEt: EditText
    private lateinit var chkRandomizeDelays: CheckBox
    private lateinit var chkAlwaysPairZeroBalance: CheckBox
    private lateinit var saveBtn: Button
    private lateinit var viewModel: MainViewModel

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_settings, container, false)
        
        viewModel = ViewModelProvider(requireActivity()).get(MainViewModel::class.java)
        val repo = AuthRepository.getInstance(requireContext())

        callModeSpinner = view.findViewById(R.id.spinner_user_call_mode)
        hangupDelayEt = view.findViewById(R.id.edit_hangup_delay)
        recallDelayEt = view.findViewById(R.id.edit_recall_delay)
        editMaxHangupEt = view.findViewById(R.id.edit_max_hangup_delay)
        editMaxRecallEt = view.findViewById(R.id.edit_max_recall_delay)
        val maxHangupContainer: LinearLayout = view.findViewById(R.id.layout_max_hangup)
        val maxRecallContainer: LinearLayout = view.findViewById(R.id.layout_max_recall)
        chkRandomizeDelays = view.findViewById(R.id.chk_randomize_delays)
        chkAlwaysPairZeroBalance = view.findViewById(R.id.chk_always_pair_zero_balance)
        saveBtn = view.findViewById(R.id.btn_save_settings)

        // Toggle visibility of both max containers when checkbox changes
        chkRandomizeDelays.setOnCheckedChangeListener { _, isChecked ->
            maxHangupContainer.visibility = if (isChecked) View.VISIBLE else View.GONE
            maxRecallContainer.visibility = if (isChecked) View.VISIBLE else View.GONE
            if (!isChecked) {
                editMaxHangupEt.setText("")
                editMaxRecallEt.setText("")
            }
        }

        // Clear validation error when inputs change
        hangupDelayEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                editMaxHangupEt.error = null
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        recallDelayEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                editMaxRecallEt.error = null
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        editMaxHangupEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // If both values present and valid, clear error
                val h = hangupDelayEt.text.toString().toIntOrNull() ?: Constants.DEFAULT_HANGUP_DELAY_SEC
                val m = editMaxHangupEt.text.toString().toIntOrNull() ?: 0
                if (m > h) editMaxHangupEt.error = null
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        editMaxRecallEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val r = recallDelayEt.text.toString().toIntOrNull() ?: Constants.DEFAULT_RECALL_DELAY_SEC
                val m = editMaxRecallEt.text.toString().toIntOrNull() ?: 0
                if (m > r) editMaxRecallEt.error = null
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        setupCallModeSpinner(repo)

        saveBtn.setOnClickListener {
            val hDelay = hangupDelayEt.text.toString().toIntOrNull() ?: Constants.DEFAULT_HANGUP_DELAY_SEC
            val rDelay = recallDelayEt.text.toString().toIntOrNull() ?: Constants.DEFAULT_RECALL_DELAY_SEC
            
            if (hDelay < 10) {
                hangupDelayEt.error = "Tối thiểu 10 giây"
                Toast.makeText(context, "Thời gian gác máy tối thiểu 10 giây", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (rDelay < 7) {
                recallDelayEt.error = "Tối thiểu 7 giây"
                Toast.makeText(context, "Thời gian gọi lại tối thiểu 7 giây", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val maxHangup = editMaxHangupEt.text.toString().toIntOrNull() ?: 0
            val maxRecall = editMaxRecallEt.text.toString().toIntOrNull() ?: 0

            // Validation: if randomize is enabled, each max must be greater than base delay
            if (chkRandomizeDelays.isChecked) {
                if (maxHangup <= hDelay) {
                    editMaxHangupEt.error = "Phải lớn hơn giá trị Hangup"
                    Toast.makeText(context, "Giá trị 'Max hangup' phải lớn hơn 'Hangup delay'", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (maxRecall <= rDelay) {
                    editMaxRecallEt.error = "Phải lớn hơn giá trị Recall"
                    Toast.makeText(context, "Giá trị 'Max recall' phải lớn hơn 'Recall delay'", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
            }

            repo.updateUserHangupDelay(repo.phone ?: "", hDelay) { hSuccess ->
                repo.updateUserRecallDelay(repo.phone ?: "", rDelay) { rSuccess ->
                    if (hSuccess && rSuccess) {
                        if (chkRandomizeDelays.isChecked) {
                            repo.updateUserMaxHangupDelay(repo.phone ?: "", maxHangup) { mhSuccess ->
                                if (mhSuccess) {
                                    repo.updateUserMaxRecallDelay(repo.phone ?: "", maxRecall) { mrSuccess ->
                                        if (mrSuccess) {
                                            repo.updateUserAlwaysPairZeroBalance(repo.phone ?: "", chkAlwaysPairZeroBalance.isChecked) {
                                                Toast.makeText(context, "Đã cập nhật cấu hình", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                        else Toast.makeText(context, "Lỗi cập nhật max recall", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(context, "Lỗi cập nhật max hangup", Toast.LENGTH_SHORT).show()
                                }
                            }
                        } else {
                            // set to 0 to disable both
                            repo.updateUserMaxHangupDelay(repo.phone ?: "", 0) { }
                            repo.updateUserMaxRecallDelay(repo.phone ?: "", 0) { }
                            repo.updateUserAlwaysPairZeroBalance(repo.phone ?: "", chkAlwaysPairZeroBalance.isChecked) {
                                Toast.makeText(context, "Đã cập nhật cấu hình", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        Toast.makeText(context, "Lỗi cập nhật cấu hình", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        // Helper to load settings (defaults + user). Pass forceRefresh=true to bypass cache
        fun loadSettings(forceRefresh: Boolean) {
            repo.getDefaultSettings { defHangup, defRecall, defMaxHangup, defMaxRecall ->
                repo.getUser(repo.phone ?: "", forceRefresh) { user ->
                    activity?.runOnUiThread {
                        // Base delays: prefer user values, fallback to defaults
                        val baseHangup = user?.hangupDelay ?: defHangup
                        val baseRecall = user?.recallDelay ?: defRecall

                        hangupDelayEt.setText(baseHangup.toString())
                        recallDelayEt.setText(baseRecall.toString())

                        // Determine whether user explicitly enabled randomize (only user settings considered)
                        val userHasMaxHangup = (user?.maxHangupDelay ?: 0) > 0
                        val userHasMaxRecall = (user?.maxRecallDelay ?: 0) > 0
                        val randomizeEnabled = userHasMaxHangup || userHasMaxRecall
                        chkRandomizeDelays.isChecked = randomizeEnabled
                        chkAlwaysPairZeroBalance.isChecked = user?.alwaysPairZeroBalance ?: false

                        val maxHangupContainerRef: LinearLayout? = view.findViewById(R.id.layout_max_hangup)
                        val maxRecallContainerRef: LinearLayout? = view.findViewById(R.id.layout_max_recall)

                        if (randomizeEnabled) {
                            // show containers and prefer user value, else fallback to default suggestion
                            maxHangupContainerRef?.visibility = View.VISIBLE
                            maxRecallContainerRef?.visibility = View.VISIBLE

                            val displayMaxHangup = if (userHasMaxHangup) user!!.maxHangupDelay else defMaxHangup
                            val displayMaxRecall = if (userHasMaxRecall) user!!.maxRecallDelay else defMaxRecall

                            editMaxHangupEt.setText(if (displayMaxHangup > 0) displayMaxHangup.toString() else "")
                            editMaxRecallEt.setText(if (displayMaxRecall > 0) displayMaxRecall.toString() else "")
                        } else {
                            // hide containers; do not pre-fill with defaults
                            maxHangupContainerRef?.visibility = View.GONE
                            maxRecallContainerRef?.visibility = View.GONE
                            editMaxHangupEt.setText("")
                            editMaxRecallEt.setText("")
                        }
                    }
                }
            }
        }

        // initial load
        loadSettings(false)

        // ensure fresh data when returning to this fragment
        // it'll fetch directly from DB bypassing cache
        view.findViewById<View>(R.id.btn_save_settings).post {
            // no-op, just ensure view exists
        }

        // onResume will trigger a forced reload
        this@SettingsFragment.view?.let { /* keep lint happy */ }

        // return view and let lifecycle handle forced refresh on resume
        return view
    }

    override fun onResume() {
        super.onResume()
        // Force refresh user data from DB each time the fragment becomes visible
        val repo = AuthRepository.getInstance(requireContext())
        // call our helper to force fetch
        // NOTE: we call the same loadSettings method defined inside onCreateView via reflection workaround
        // Simpler approach: replicate minimal logic to call getDefaultSettings + getUser(forceRefresh=true)
        repo.getDefaultSettings { defHangup, defRecall, defMaxHangup, defMaxRecall ->
            repo.getUser(repo.phone ?: "", true) { user ->
                activity?.runOnUiThread {
                    val baseHangup = user?.hangupDelay ?: defHangup
                    val baseRecall = user?.recallDelay ?: defRecall
                    hangupDelayEt.setText(baseHangup.toString())
                    recallDelayEt.setText(baseRecall.toString())

                    val userHasMaxHangup = (user?.maxHangupDelay ?: 0) > 0
                    val userHasMaxRecall = (user?.maxRecallDelay ?: 0) > 0
                    val randomizeEnabled = userHasMaxHangup || userHasMaxRecall
                    chkRandomizeDelays.isChecked = randomizeEnabled
                    chkAlwaysPairZeroBalance.isChecked = user?.alwaysPairZeroBalance ?: false

                    val maxHangupContainerRef: LinearLayout? = view?.findViewById(R.id.layout_max_hangup)
                    val maxRecallContainerRef: LinearLayout? = view?.findViewById(R.id.layout_max_recall)

                    if (randomizeEnabled) {
                        maxHangupContainerRef?.visibility = View.VISIBLE
                        maxRecallContainerRef?.visibility = View.VISIBLE

                        val displayMaxHangup = if (userHasMaxHangup) user!!.maxHangupDelay else defMaxHangup
                        val displayMaxRecall = if (userHasMaxRecall) user!!.maxRecallDelay else defMaxRecall

                        editMaxHangupEt.setText(if (displayMaxHangup > 0) displayMaxHangup.toString() else "")
                        editMaxRecallEt.setText(if (displayMaxRecall > 0) displayMaxRecall.toString() else "")
                    } else {
                        maxHangupContainerRef?.visibility = View.GONE
                        maxRecallContainerRef?.visibility = View.GONE
                        editMaxHangupEt.setText("")
                        editMaxRecallEt.setText("")
                    }
                }
            }
        }
    }

    private fun setupCallModeSpinner(repo: AuthRepository) {
        val callModeOptions = listOf(
            "Liên lạc 2 chiều" to Constants.CALL_MODE_BIDIRECTIONAL,
            "Chỉ gọi" to Constants.CALL_MODE_CALL_ONLY,
            "Chỉ nhận" to Constants.CALL_MODE_RECEIVE_ONLY
        )
        
        val adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_item,
            callModeOptions.map { it.first }
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        callModeSpinner.adapter = adapter
        
        repo.getUser(repo.phone ?: "") { user ->
            user?.let { u ->
                val currentIndex = callModeOptions.indexOfFirst { opt -> opt.second == u.callMode }
                activity?.runOnUiThread {
                    callModeSpinner.setSelection(if (currentIndex >= 0) currentIndex else 0)
                }
            }
        }
        
        callModeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            private var isInitialSelection = true
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (isInitialSelection) {
                    isInitialSelection = false
                    return
                }
                val selectedMode = callModeOptions[pos].second
                repo.updateUserCallMode(repo.phone ?: "", selectedMode) { success ->
                    if (success) {
                        Toast.makeText(context, "Đã cập nhật chế độ: ${callModeOptions[pos].first}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }
}
