package com.martonegyed.di

import com.martonegyed.data.remote.account.AccountServices
import io.github.jan.supabase.SupabaseClient
import org.koin.dsl.module

fun accountModule(services: AccountServices) = module {
    single { services }
    if (services.isConfigured) {
        single<SupabaseClient> {
            services.client
        }
    }
}
