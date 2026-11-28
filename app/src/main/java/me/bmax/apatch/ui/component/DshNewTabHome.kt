package me.bmax.apatch.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 浏览器「新标签页」主页。
 *
 * ## 为什么需要一个专门的主页
 *
 * 原来 `onNewTab` 直接开 [me.bmax.apatch.dsh.DshRuntime.webUrl]（也就是 dsh 的对话界面）。
 * 后果是新标签页**永远是同一个 dsh 页面** —— 用户想"开个空白页再输入网址"根本做不到，
 * 只能开出一个和当前一模一样的页面。
 *
 * ## 为什么自己画而不是加载 about:blank
 *
 * WebView 的 about:blank 是一片纯白，没有任何输入入口 —— 用户还得先点地址栏。
 * 原生 Compose 画一屏"大字 + 搜索框"能做到：点进来就能直接输入，回车即走。
 *
 * ## 与地址栏的分工
 *
 * 这里只负责"把用户输入变成一次导航"（[onSubmit]）。真正的 URL/搜索词判定、
 * 协议补全、搜索引擎选择都在 [DshNewTabResolver] 里 —— 那是纯函数，可单测。
 */
@Composable
fun DshNewTabHome(
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var input by remember { mutableStateOf("") }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // 大字：这是"新标签页"唯一的身份标识。用 ExtraBold 而不是常规字重，
            // 是因为它在一片空白里要能一眼认出"这是首页"而不是"页面加载失败"。
            Text(
                text = "DSH-Folk",
                fontSize = 40.sp,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(24.dp))

            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                placeholder = { Text("搜索或输入网址") },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                textStyle = LocalTextStyle.current.copy(fontSize = 15.sp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(
                    onGo = {
                        val text = input.trim()
                        if (text.isNotEmpty()) onSubmit(text)
                    },
                ),
            )
        }
    }
}