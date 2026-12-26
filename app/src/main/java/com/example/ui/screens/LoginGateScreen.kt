package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.components.safePainterResource

@Composable
fun LoginGateScreen(
    message: String,
    isLoading: Boolean,
    authStatusText: String,
    onGoogleSignIn: () -> Unit,
    onFacebookSignIn: () -> Unit,
    onContinueAsGuest: () -> Unit
) {
    BackHandler(enabled = true) { }
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0B0D12)).padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Image(
                painter = safePainterResource(id = R.drawable.ic_launcher),
                contentDescription = "AniKuroi",
                modifier = Modifier.size(112.dp)
            )
            Spacer(modifier = Modifier.height(22.dp))
            Text("Welcome to AniKuroi", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(modifier = Modifier.height(8.dp))
            Text("Sign in to continue to your anime universe", color = Color(0xFFB7BAC6), fontSize = 14.sp, textAlign = TextAlign.Center)
            Spacer(modifier = Modifier.height(32.dp))
            Button(
                onClick = onGoogleSignIn,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF202124))
            ) {
                if (isLoading) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                else Text("G", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.width(12.dp))
                Text("Continue with Google", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onFacebookSignIn,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1877F2), contentColor = Color.White)
            ) {
                Text("f", fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(modifier = Modifier.width(12.dp))
                Text("Continue with Facebook", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = onContinueAsGuest,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF292D38),
                    contentColor = Color.White
                )
            ) {
                Text("Continue without sign in", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            if (message.isNotBlank()) {
                Spacer(modifier = Modifier.height(18.dp))
                Text(message, color = Color(0xFFFFB4AB), fontSize = 12.sp, textAlign = TextAlign.Center)
            }
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = authStatusText.ifBlank { "Sign-in is optional. You can continue as a guest." },
                color = Color(0xFFB7BAC6),
                fontSize = 11.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}
