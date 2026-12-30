package com.goldenduck.scoring

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator

class ScorecardFragment : Fragment() {
    private var viewPager: ViewPager2? = null
    private var tabLayout: TabLayout? = null
    private var tabMediator: TabLayoutMediator? = null
    private var currentTabLabels: List<String> = emptyList()
    private var lastAutoSelectedInnings: Innings? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val v = inflater.inflate(R.layout.fragment_scorecard, container, false)
        viewPager = v.findViewById(R.id.viewPagerInnings)
        tabLayout = v.findViewById(R.id.tabLayoutInnings)
        currentTabLabels = emptyList()
        tabMediator = null
        lastAutoSelectedInnings = null

        setupInningsTabs()
        return v
    }

    override fun onDestroyView() {
        tabMediator?.detach()
        tabMediator = null
        viewPager = null
        tabLayout = null
        currentTabLabels = emptyList()
        super.onDestroyView()
    }

    private fun setupInningsTabs() {
        val act = activity as? ScoringProvider
        val match = act?.match ?: return

        val i1 = match.firstInnings
        val mainLabel1 = i1?.battingTeam ?: match.teamA ?: "Team 1"
        val mainLabel2 = i1?.bowlingTeam ?: match.teamB ?: "Team 2"
        val soEntries = SuperOverHelper.getOrderedSuperOverInnings(match)

        val newLabels = buildList {
            add(mainLabel1)
            add(mainLabel2)
            soEntries.forEach { add(SuperOverHelper.formatSuperOverTabLabel(it)) }
        }

        val tabsChanged = newLabels != currentTabLabels || viewPager?.adapter == null
        if (tabsChanged) {
            val hadTabsBefore = currentTabLabels.isNotEmpty()
            val prevCount = currentTabLabels.size
            currentTabLabels = newLabels

            tabLayout?.let { tl ->
                tl.tabMode = if (newLabels.size > 2) TabLayout.MODE_SCROLLABLE else TabLayout.MODE_FIXED
                tl.tabGravity = if (newLabels.size > 2) TabLayout.GRAVITY_CENTER else TabLayout.GRAVITY_FILL
            }

            viewPager?.adapter = object : FragmentStateAdapter(this) {
                override fun createFragment(position: Int): Fragment {
                    return InningsScorecardFragment.newInstance(position)
                }

                override fun getItemCount(): Int = currentTabLabels.size
            }

            tabMediator?.detach()
            tabLayout?.let { tl ->
                viewPager?.let { vp ->
                    tabMediator = TabLayoutMediator(tl, vp) { tab, position ->
                        tab.text = currentTabLabels.getOrNull(position) ?: ""
                    }.also { it.attach() }
                }
            }

            if (soEntries.isNotEmpty() && (SuperOverHelper.state.isSuperOverActive || (hadTabsBefore && newLabels.size > prevCount))) {
                val activeSoIdx = soEntries.indexOfFirst {
                    it.innings === SuperOverHelper.state.superOverInnings || it.innings === match.currentInnings
                }
                val targetIndex = if (activeSoIdx >= 0) 2 + activeSoIdx else newLabels.size - 1
                viewPager?.setCurrentItem(targetIndex, false)
                lastAutoSelectedInnings = soEntries.getOrNull(targetIndex - 2)?.innings
            } else if (!hadTabsBefore && match.secondInnings != null && !match.secondInnings!!.isComplete && !act.isFinished) {
                viewPager?.setCurrentItem(1, false)
                lastAutoSelectedInnings = match.secondInnings
            } else if (!hadTabsBefore) {
                viewPager?.setCurrentItem(0, false)
            }
            return
        }

        // Handle transition to 2nd main innings when label names stayed identical
        val i2 = match.secondInnings
        if (!SuperOverHelper.state.isSuperOverActive && i2 != null && !i2.isComplete && !act.isFinished) {
            if (lastAutoSelectedInnings !== i2 && viewPager?.currentItem == 0) {
                viewPager?.setCurrentItem(1, false)
                lastAutoSelectedInnings = i2
            }
        }
    }

    fun notifyInningsChange() {
        if (viewPager != null) {
            setupInningsTabs()
        }
    }

    fun updateUI() {
        if (!isAdded) return

        // Ensure innings tabs stay in sync (e.g. when Super Over starts or config changes)
        setupInningsTabs()

        for (f in childFragmentManager.fragments) {
            if (f is InningsScorecardFragment && f.isAdded) {
                f.updateUI()
            }
        }
    }
}
